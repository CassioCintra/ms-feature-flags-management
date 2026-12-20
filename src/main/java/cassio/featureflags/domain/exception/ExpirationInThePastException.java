package cassio.featureflags.domain.exception;

public class ExpirationInThePastException extends RuntimeException {

    public ExpirationInThePastException() {
        super("The expiration date has already passed.");
    }
}
