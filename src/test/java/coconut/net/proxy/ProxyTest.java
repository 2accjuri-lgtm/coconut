package coconut.net.proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProxyTest {

    @Test
    void parsesAllFormats() {
        ProxyEntry a = ProxyEntry.parse("1.2.3.4:1080");
        assertEquals("1.2.3.4", a.host());
        assertEquals(1080, a.port());
        assertFalse(a.hasLogin());

        ProxyEntry b = ProxyEntry.parse("  proxy.example:9050:bob:geheim:1 ");
        assertNull(b); // 5 Teile - unlesbar

        ProxyEntry c = ProxyEntry.parse("proxy.example:9050:bob:geheim");
        assertEquals("bob", c.user());
        assertEquals("geheim", c.pass());

        ProxyEntry d = ProxyEntry.parse("socks5://bob:p@ss@5.6.7.8:1081");
        assertNotNull(d);
        assertEquals("bob", d.user());
        assertEquals("p@ss", d.pass()); // das letzte @ trennt Login und Adresse
        assertEquals("5.6.7.8", d.host());

        assertNull(ProxyEntry.parse("# Kommentar"));
        assertNull(ProxyEntry.parse(""));
        assertNull(ProxyEntry.parse("1.2.3.4:99999"));
        assertNull(ProxyEntry.parse("1.2.3.4"));
        assertFalse(c.toString().contains("geheim"));
    }

    @Test
    void onlyOneAccountPerProxy() {
        List<ProxyEntry> list = List.of(ProxyEntry.parse("1.1.1.1:1"), ProxyEntry.parse("2.2.2.2:2"));
        Map<String, String[]> map = new HashMap<>();
        assertEquals("1.1.1.1:1", ProxyStore.pick(map, list, "a", "Anna"));
        assertEquals("2.2.2.2:2", ProxyStore.pick(map, list, "b", "Ben"));
        assertNull(ProxyStore.pick(map, list, "c", "Cleo"));
        // bleibt fest
        assertEquals("1.1.1.1:1", ProxyStore.pick(map, list, "a", "Anna"));
        // Proxy aus der Liste entfernt: Zuordnung faellt weg, ein anderer wird frei
        List<ProxyEntry> shorter = List.of(ProxyEntry.parse("2.2.2.2:2"), ProxyEntry.parse("3.3.3.3:3"));
        assertEquals("3.3.3.3:3", ProxyStore.pick(map, shorter, "a", "Anna"));
        assertEquals("2.2.2.2:2", ProxyStore.pick(map, shorter, "b", "Ben"));
    }

    @Test
    void storeKeepsAssignmentInFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(ProxyStore.LIST_FILE), "# Liste\n1.1.1.1:1\nkaputt\n2.2.2.2:2:u:p\n");
        ProxyStore s = new ProxyStore(dir);
        assertEquals(2, s.list().size());
        assertEquals(1, s.unreadable());
        assertEquals("1.1.1.1:1", s.assign("uuid-a", "Anna").key());
        assertEquals("u@2.2.2.2:2", s.assign("uuid-b", "Ben").key());
        assertNull(s.assign("uuid-c", "Cleo"));
        ProxyStore again = new ProxyStore(dir);
        assertEquals("u@2.2.2.2:2", again.assigned("uuid-b"));
        assertEquals(2, again.assignedCount());
        again.release("uuid-a");
        assertEquals("1.1.1.1:1", again.assign("uuid-c", "Cleo").key());
        // Account ohne Proxy: bekommt keinen, belegt keinen, bleibt so
        again.setDirect("uuid-main", "Haupt", true);
        assertTrue(again.isDirect("uuid-main"));
        assertNull(again.assign("uuid-main", "Haupt"));
        assertTrue(again.isDirect("uuid-main"));
        assertEquals(2, again.assignedCount());
        again.setDirect("uuid-main", "Haupt", false);
        assertFalse(again.isDirect("uuid-main"));
        again.add(ProxyEntry.parse("3.3.3.3:3"));
        again.add(ProxyEntry.parse("3.3.3.3:3"));
        assertEquals(3, again.list().size());
    }

    @Test
    void releaseAllFreesEveryProxyButKeepsDirect(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(ProxyStore.LIST_FILE), "1.1.1.1:1\n2.2.2.2:2\n");
        ProxyStore s = new ProxyStore(dir);
        s.assign("uuid-a", "Anna");
        s.assign("uuid-b", "Ben");
        s.setDirect("uuid-main", "Haupt", true);
        assertNull(s.assign("uuid-c", "Cleo"));
        assertEquals(2, s.releaseAll());
        assertEquals(0, s.assignedCount());
        assertTrue(s.isDirect("uuid-main"));
        // Neue Accounts bekommen jetzt die freien Proxys
        assertEquals("1.1.1.1:1", s.assign("uuid-c", "Cleo").key());
        assertEquals("2.2.2.2:2", s.assign("uuid-d", "Dora").key());
        assertEquals(2, s.releaseAll());
    }

    @Test
    void socks5HandshakeWithLoginThenPassThrough() throws Exception {
        ProxyEntry p = ProxyEntry.parse("9.9.9.9:1080:bob:pw");
        Socks5Handler h = new Socks5Handler(p, InetAddress.getByAddress(new byte[] {10, 0, 0, 7}), 25565);
        EmbeddedChannel ch = new EmbeddedChannel(h);

        assertArrayEquals(new byte[] {5, 2, 0, 2}, bytes(ch.readOutbound()));
        // Minecraft schreibt schon - muss warten
        ch.writeAndFlush(Unpooled.wrappedBuffer(new byte[] {42}));
        ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {5, 2}));
        byte[] login = bytes(ch.readOutbound());
        assertEquals(1, login[0]);
        assertEquals("bob", new String(login, 2, 3, StandardCharsets.UTF_8));
        ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {1, 0}));
        assertArrayEquals(new byte[] {5, 1, 0, 1, 10, 0, 0, 7, 0x63, (byte) 0xDD}, bytes(ch.readOutbound()));
        // Antwort + gleich das erste Server-Byte im selben Paket
        ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {5, 0, 0, 1, 1, 2, 3, 4, 0, 80, 77}));
        assertArrayEquals(new byte[] {42}, bytes(ch.readOutbound()));
        ByteBuf first = ch.readInbound();
        assertEquals(77, first.readByte());
        first.release();
        assertNull(ch.pipeline().get(Socks5Handler.class));
        assertTrue(ch.isOpen());
    }

    @Test
    void socks5FailsOnWrongPassword() throws Exception {
        Socks5Handler h = new Socks5Handler(ProxyEntry.parse("9.9.9.9:1080:bob:pw"), InetAddress.getByName("10.0.0.7"), 25565);
        EmbeddedChannel ch = new EmbeddedChannel(h);
        ch.readOutbound();
        ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {5, 2}));
        ch.readOutbound();
        Exception e = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> {
            ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {1, 1}));
            ch.checkException();
        });
        assertTrue(e.getMessage().contains("Passwort"), e.getMessage());
        assertFalse(ch.isOpen());
    }

    private static byte[] bytes(Object o) {
        ByteBuf b = (ByteBuf) o;
        byte[] out = new byte[b.readableBytes()];
        b.readBytes(out);
        b.release();
        return out;
    }
}
