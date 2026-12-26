import java.io.File;
import java.net.*;

/** Keeps server classes off the system class path, as Paper's launcher does. */
public class Launch {
    public static void main(String[] args) throws Exception {
        var server = new URLClassLoader(new URL[]{new File(args[0]).toURI().toURL()}, ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(server);
        server.loadClass("ServerMain").getMethod("run", String.class).invoke(null, args[1]);
    }
}
