package coconut.net.proxy;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/**
 * SOCKS5-Handshake (RFC 1928, Login nach RFC 1929) als erster Handler der Minecraft-Verbindung. Die TCP-Verbindung geht
 * zum Proxy; dieser Handler verhandelt die Weiterleitung zum eigentlichen Server und haelt so lange alles zurueck, was
 * Minecraft schon schreibt (Handshake-Paket). Danach nimmt er sich selbst aus der Pipeline - ab dann fliessen die Bytes
 * unveraendert.
 */
public final class Socks5Handler extends ChannelDuplexHandler {
    private enum State { GREETING, AUTH, CONNECT, DONE, FAILED }

    private static final int TIMEOUT_SECONDS = 15;

    private final ProxyEntry proxy;
    private final InetAddress target;
    private final int targetPort;

    private State state = State.GREETING;
    private ByteBuf buffer;
    private final Queue<Object[]> pending = new ArrayDeque<>();
    private ScheduledFuture<?> timeout;

    public Socks5Handler(ProxyEntry proxy, InetAddress target, int targetPort) {
        this.proxy = proxy;
        this.target = target;
        this.targetPort = targetPort;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        buffer = ctx.alloc().buffer();
        timeout = ctx.executor().schedule(() -> fail(ctx, "keine Antwort vom Proxy (" + TIMEOUT_SECONDS + " s)"),
            TIMEOUT_SECONDS, TimeUnit.SECONDS);
        ByteBuf hello = ctx.alloc().buffer(4);
        hello.writeByte(5);
        if (proxy.hasLogin()) {
            hello.writeByte(2).writeByte(0x00).writeByte(0x02);
        } else {
            hello.writeByte(1).writeByte(0x00);
        }
        ctx.writeAndFlush(hello);
        ctx.fireChannelActive();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (state == State.DONE) {
            ctx.fireChannelRead(msg);
            return;
        }
        if (!(msg instanceof ByteBuf in)) {
            ReferenceCountUtil.release(msg);
            return;
        }
        try {
            buffer.writeBytes(in);
        } finally {
            in.release();
        }
        step(ctx);
    }

    private void step(ChannelHandlerContext ctx) {
        while (state != State.DONE && state != State.FAILED) {
            switch (state) {
                case GREETING -> {
                    if (buffer.readableBytes() < 2) return;
                    int version = buffer.readUnsignedByte();
                    int method = buffer.readUnsignedByte();
                    if (version != 5) {
                        fail(ctx, "kein SOCKS5-Proxy (Antwort-Version " + version + ")");
                        return;
                    }
                    if (method == 0x02 && proxy.hasLogin()) {
                        sendLogin(ctx);
                        state = State.AUTH;
                    } else if (method == 0x00) {
                        sendConnect(ctx);
                        state = State.CONNECT;
                    } else {
                        fail(ctx, proxy.hasLogin() ? "Proxy nimmt keine Anmeldung an" : "Proxy verlangt Benutzername und Passwort");
                        return;
                    }
                }
                case AUTH -> {
                    if (buffer.readableBytes() < 2) return;
                    buffer.readUnsignedByte();
                    int status = buffer.readUnsignedByte();
                    if (status != 0) {
                        fail(ctx, "Benutzername oder Passwort falsch");
                        return;
                    }
                    sendConnect(ctx);
                    state = State.CONNECT;
                }
                case CONNECT -> {
                    if (buffer.readableBytes() < 5) return;
                    int start = buffer.readerIndex();
                    int reply = buffer.getUnsignedByte(start + 1);
                    int type = buffer.getUnsignedByte(start + 3);
                    int addrLen = switch (type) {
                        case 0x01 -> 4;
                        case 0x04 -> 16;
                        case 0x03 -> 1 + buffer.getUnsignedByte(start + 4);
                        default -> -1;
                    };
                    if (reply != 0) {
                        fail(ctx, replyText(reply));
                        return;
                    }
                    if (addrLen < 0) {
                        fail(ctx, "unbekannte Antwort vom Proxy");
                        return;
                    }
                    int total = 4 + addrLen + 2;
                    if (buffer.readableBytes() < total) return;
                    buffer.skipBytes(total);
                    established(ctx);
                    return;
                }
                default -> {
                    return;
                }
            }
        }
    }

    private void sendLogin(ChannelHandlerContext ctx) {
        byte[] u = proxy.user().getBytes(StandardCharsets.UTF_8);
        byte[] p = proxy.pass().getBytes(StandardCharsets.UTF_8);
        ByteBuf out = ctx.alloc().buffer(3 + u.length + p.length);
        out.writeByte(1).writeByte(u.length).writeBytes(u).writeByte(p.length).writeBytes(p);
        ctx.writeAndFlush(out);
    }

    private void sendConnect(ChannelHandlerContext ctx) {
        byte[] addr = target.getAddress();
        ByteBuf out = ctx.alloc().buffer(6 + addr.length);
        out.writeByte(5).writeByte(1).writeByte(0);
        if (target instanceof Inet6Address) out.writeByte(0x04);
        else if (target instanceof Inet4Address) out.writeByte(0x01);
        out.writeBytes(addr).writeShort(targetPort);
        ctx.writeAndFlush(out);
    }

    private void established(ChannelHandlerContext ctx) {
        state = State.DONE;
        if (timeout != null) timeout.cancel(false);
        ByteBuf rest = buffer.isReadable() ? buffer.readRetainedSlice(buffer.readableBytes()) : null;
        buffer.release();
        buffer = null;
        while (!pending.isEmpty()) {
            Object[] w = pending.poll();
            ctx.write(w[0], (ChannelPromise) w[1]);
        }
        ctx.flush();
        var pipeline = ctx.pipeline();
        pipeline.remove(this);
        if (rest != null) pipeline.fireChannelRead(rest);
    }

    private void fail(ChannelHandlerContext ctx, String why) {
        if (state == State.DONE || state == State.FAILED) return;
        state = State.FAILED;
        if (timeout != null) timeout.cancel(false);
        IOException e = new IOException("Proxy " + proxy + ": " + why);
        while (!pending.isEmpty()) {
            Object[] w = pending.poll();
            ReferenceCountUtil.release(w[0]);
            ((ChannelPromise) w[1]).tryFailure(e);
        }
        if (buffer != null) {
            buffer.release();
            buffer = null;
        }
        ctx.fireExceptionCaught(e);
        ctx.close();
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (state == State.DONE) {
            ctx.write(msg, promise);
            return;
        }
        if (state == State.FAILED) {
            ReferenceCountUtil.release(msg);
            promise.tryFailure(new IOException("Proxy-Verbindung fehlgeschlagen"));
            return;
        }
        pending.add(new Object[] {msg, promise});
    }

    @Override
    public void flush(ChannelHandlerContext ctx) throws Exception {
        if (state == State.DONE) ctx.flush(); // sonst: kommt gesammelt nach dem Handshake
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        if (state != State.DONE && state != State.FAILED) fail(ctx, "Proxy hat die Verbindung getrennt");
        ctx.fireChannelInactive();
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        if (timeout != null) timeout.cancel(false);
        if (buffer != null) {
            buffer.release();
            buffer = null;
        }
    }

    private static String replyText(int code) {
        return switch (code) {
            case 1 -> "Proxy-Fehler";
            case 2 -> "Proxy verbietet die Verbindung";
            case 3 -> "Netz nicht erreichbar";
            case 4 -> "Server nicht erreichbar";
            case 5 -> "Server lehnt ab";
            case 6 -> "Zeit abgelaufen";
            default -> "Fehler " + code;
        };
    }
}
