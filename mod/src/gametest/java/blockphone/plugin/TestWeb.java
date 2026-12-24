package blockphone.plugin;

import java.net.InetSocketAddress;
import java.util.logging.Logger;

/** Öffnet den Smartphone-Zugang für den Spieltest. */
public final class TestWeb {
    public static AutoCloseable start(Hub hub) {
        WebServer web = new WebServer(new InetSocketAddress("127.0.0.1", 8790), hub, Logger.getLogger("web"));
        web.start();
        return () -> web.stop(1000);
    }
}
