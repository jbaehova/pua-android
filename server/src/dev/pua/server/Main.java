package dev.pua.server;

/**
 * Phone-side server of pua-android.
 *
 * Started by the host with adb, under the shell user, without installing anything:
 *   adb shell CLASSPATH=/data/local/tmp/pua-server-VERSION.jar app_process / dev.pua.server.Main --socket NAME
 *
 * It listens on an abstract Unix socket and answers one JSON request per line. It exits by itself when no
 * client has been connected for --idle-ms, and it always releases its virtual displays before exiting.
 */
public final class Main {

    public static final String VERSION = "0.1.0";

    /** Lets the host tell a restarted server from the one it talked to before, since refs restart with it. */
    public static final long STARTED_AT = System.currentTimeMillis();

    /** Hash of the jar, passed by the host, so the host can replace a server from another build. */
    static String build = "";

    private Main() {
    }

    public static void main(String[] args) {
        String socket = "pua-android";
        long idleMs = 60_000;
        boolean recover = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--socket":
                    socket = args[++i];
                    break;
                case "--idle-ms":
                    idleMs = Long.parseLong(args[++i]);
                    break;
                case "--build":
                    build = args[++i];
                    break;
                case "--recover":
                    recover = true;
                    break;
                case "--version":
                    System.out.println(VERSION);
                    System.exit(0);
                    return;
                default:
                    System.err.println("unknown argument: " + args[i]);
            }
        }
        Server server = new Server(socket, idleMs);
        int code = 0;
        try {
            if (recover) server.recover();
            else server.run();
        } catch (Throwable t) {
            System.out.println("error " + t);
            t.printStackTrace();
            code = 1;
        } finally {
            server.shutdown();
            System.out.flush();
            // Handler threads and binder threads would keep the process alive, and a live process keeps
            // released displays alive in SurfaceFlinger. Always exit explicitly.
            System.exit(code);
        }
    }
}
