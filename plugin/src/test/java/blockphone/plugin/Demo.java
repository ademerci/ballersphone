package blockphone.plugin;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.logging.Logger;

/** Startet nur den Smartphone-Zugang mit zwei Testnutzern und druckt ihre Codes. */
public final class Demo {
    public static void main(String[] args) throws Exception {
        Hub hub = new Hub(Files.createTempDirectory("blockphone").resolve("data.json"), System::currentTimeMillis);
        hub.know("00000000-0000-0000-0000-000000000001", "Alex", "");
        hub.know("00000000-0000-0000-0000-000000000002", "Steve", "");
        new WebServer(new InetSocketAddress("127.0.0.1", 8790), hub, Logger.getLogger("demo")).start();
        System.out.println("CODES " + hub.newCode("00000000-0000-0000-0000-000000000001")
                + " " + hub.newCode("00000000-0000-0000-0000-000000000002"));
        while (true) {
            Thread.sleep(1000);
            hub.tick();
        }
    }
}
