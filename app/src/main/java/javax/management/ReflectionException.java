package javax.management;

/**
 * Minimal stub for a class that Apache MINA sshd references reflectively
 * when loading security providers. Android's runtime has no JMX, so the
 * real class is absent; sshd only needs it present for class resolution
 * during provider discovery. PocketGit never calls JMX APIs.
 */
public class ReflectionException extends Exception {
    private static final long serialVersionUID = 1L;

    public ReflectionException() {
        super();
    }

    public ReflectionException(String message) {
        super(message);
    }

    public ReflectionException(String message, Exception cause) {
        super(message, cause);
    }
}
