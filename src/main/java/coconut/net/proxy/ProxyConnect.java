package coconut.net.proxy;

import coconut.Coconut;
import coconut.module.Modules;
import coconut.modules.player.ProxyModule;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.session.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.util.Locale;

/**
 * Leitet die Minecraft-Verbindung zum Server ueber den SOCKS5-Proxy des eingeloggten Accounts, solange das Modul
 * "proxy" an ist. Ist kein Proxy frei, wird gar nicht verbunden - nie still ohne Proxy (sonst saehe der Server die echte
 * IP).
 */
public final class ProxyConnect {
    private static final Logger LOG = LoggerFactory.getLogger("Coconut Proxy");
    private static ProxyStore store;

    private ProxyConnect() {}

    public static synchronized ProxyStore store() {
        if (store == null) store = new ProxyStore(Coconut.FOLDER);
        return store;
    }

    /** Schluessel des eingeloggten Accounts (UUID, sonst Name). */
    public static String account(Session s) {
        if (s == null) return "?";
        return s.getUuidOrNull() != null ? s.getUuidOrNull().toString() : "name:" + s.getUsername().toLowerCase(Locale.ROOT);
    }

    private static boolean active() {
        ProxyModule m = Modules.get(ProxyModule.class);
        return m != null && m.isActive();
    }

    /** Ersetzt {@code bootstrap.connect(address, port)} in {@code ClientConnection.connect}. */
    public static ChannelFuture connect(Bootstrap bootstrap, InetAddress address, int port) {
        if (!active() || address.isLoopbackAddress() || address.isAnyLocalAddress()) return bootstrap.connect(address, port);
        Session session = MinecraftClient.getInstance().getSession();
        String name = session == null ? "?" : session.getUsername();
        if (store().isDirect(account(session))) {
            LOG.info("{} verbindet ohne Proxy (so eingestellt)", name);
            return bootstrap.connect(address, port);
        }
        ProxyEntry proxy;
        try {
            proxy = store().assign(account(session), name);
        } catch (IOException e) {
            return failed(bootstrap, "Proxy-Liste nicht lesbar: " + e.getMessage());
        }
        if (proxy == null) {
            int total = store().list().size();
            return failed(bootstrap, total == 0
                ? "Proxy ist an, aber die Proxy-Liste ist leer (coconut/" + ProxyStore.LIST_FILE + ")"
                : "Kein freier Proxy für " + name + " - alle " + total + " gehören schon anderen Accounts");
        }
        LOG.info("{} verbindet über Proxy {} zu {}:{}", name, proxy, address.getHostAddress(), port);
        ChannelHandler original = bootstrap.config().handler();
        ProxyEntry p = proxy;
        bootstrap.handler(new ChannelInitializer<Channel>() {
            @Override
            protected void initChannel(Channel channel) {
                channel.pipeline().addLast("coconut_socks5", new Socks5Handler(p, address, port));
                channel.pipeline().addLast(original);
            }
        });
        return bootstrap.connect(proxy.host(), proxy.port());
    }

    /** Nicht verbinden: der Verbindungsbildschirm zeigt den Grund (Ursache der Ausnahme). */
    private static ChannelFuture failed(Bootstrap bootstrap, String why) {
        LOG.warn(why);
        throw new UncheckedIOException(new ConnectException(why));
    }
}
