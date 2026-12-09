package coconut.mixin;

import coconut.net.proxy.ProxyConnect;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import net.minecraft.network.ClientConnection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.net.InetAddress;

/** Serververbindung ueber den SOCKS5-Proxy des Accounts (Modul "proxy"), siehe {@link ProxyConnect}. */
@Mixin(ClientConnection.class)
public abstract class ClientConnectionProxyMixin {
    @Redirect(
        method = "connect(Ljava/net/InetSocketAddress;Lnet/minecraft/network/NetworkingBackend;Lnet/minecraft/network/ClientConnection;)Lio/netty/channel/ChannelFuture;",
        at = @At(value = "INVOKE", target = "Lio/netty/bootstrap/Bootstrap;connect(Ljava/net/InetAddress;I)Lio/netty/channel/ChannelFuture;")
    )
    private static ChannelFuture coconut$proxyConnect(Bootstrap bootstrap, InetAddress address, int port) {
        return ProxyConnect.connect(bootstrap, address, port);
    }
}
