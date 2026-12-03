package my.project.orderservice.exception;

/**
 * Another service has no running instance registered in Eureka (e.g. it is down or still starting).
 */
public class ServiceUnavailableException extends RuntimeException {

    private final String serviceId;

    public ServiceUnavailableException(String serviceId, Throwable cause) {
        super("No instances of %s are available".formatted(serviceId), cause);
        this.serviceId = serviceId;
    }

    public String getServiceId() {
        return serviceId;
    }
}
