package my.project.events;

/**
 * Kafka topic names. The record key is always the order id, so all messages of one order keep their order.
 */
public final class Topics {

    public static final String INVENTORY_COMMANDS = "inventory.commands";
    public static final String INVENTORY_EVENTS = "inventory.events";
    public static final String ORDER_EVENTS = "order.events";

    private static final String DLT_SUFFIX = ".dlt";

    private Topics() {
    }

    /**
     * Name of the dead-letter topic of the given topic.
     */
    public static String dlt(String topic) {
        return topic + DLT_SUFFIX;
    }
}
