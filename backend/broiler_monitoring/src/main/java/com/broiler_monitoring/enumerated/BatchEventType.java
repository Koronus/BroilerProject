package com.broiler_monitoring.enumerated;

public enum BatchEventType {
    BATCH_CREATED("Создание партии"),
    VACCINATION("Вакцинация"),
    WEIGHING("Взвешивание"),
    MORTALITY_RECORDED("Регистрация падежа"),
    BATCH_UPDATED("Изменение параметров"),
    BATCH_COMPLETED("Завершение партии"),
    SHIPMENT("Отгрузка"),
    // Kept for reading V25 records and compatibility with earlier clients.
    MORTALITY("Падёж"),
    PARAMS_CHANGED("Изменение параметров"),
    BATCH_CLOSED("Завершение партии"),
    OTHER("Прочее"); // На всякий случай

    private final String label;

    BatchEventType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public BatchEventType canonical() {
        return switch (this) {
            case MORTALITY -> MORTALITY_RECORDED;
            case PARAMS_CHANGED -> BATCH_UPDATED;
            case BATCH_CLOSED -> BATCH_COMPLETED;
            default -> this;
        };
    }
}
