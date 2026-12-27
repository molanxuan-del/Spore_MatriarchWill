package dev.matriarchwill.registry;

import static dev.matriarchwill.core.Protocol.*;

/** Internal order-line identity. Optional product and template are only meaningful for a carrier. */
public record SpawnParams(String orderId, int line, int attempt, String producerRef, String species,
                          String variant, String templateId, Integer templateVer, int count) {
    public SpawnParams {
        id(orderId);
        id(producerRef);
        require(line >= 0 && attempt >= 0 && count >= 1 && count <= 32);
        require((templateId == null) == (templateVer == null));
        if (templateId != null) {
            id(templateId);
            require(templateVer >= 0);
        }
    }
}
