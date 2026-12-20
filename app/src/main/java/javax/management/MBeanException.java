package javax.management;

/**
 * Minimal stub for a class that security-provider loading references
 * reflectively. Android's runtime has no JMX; sshd only needs the class
 * present for resolution. PocketGit never calls JMX APIs.
 */
public class MBeanException extends Exception {
    private static final long serialVersionUID = 1L;

    public MBeanException() {
        super();
    }

    public MBeanException(String message) {
        super(message);
    }

    public MBeanException(String message, Exception cause) {
        super(message, cause);
    }
}
