package dev.matriarchwill.api;

import dev.matriarchwill.registry.QueenToolHandler;
import dev.matriarchwill.core.Envelope.ToolRequest;
import java.util.List;
import java.util.Optional;

/** Physical renderer boundary. The client hands back a completion token, never a live frame object. */
public interface VisionService {
    /** Return handler implementations for capture_image, list_images, read_image. */
    List<QueenToolHandler> handlers();

    boolean rendererAvailable();
    /** False keeps the same request queued until the asynchronous physical image check completes. */
    boolean prepareRead(ToolRequest request, long nowTick);
    /** A pending capture consumes no energy. Only a confirmed delivery can incur the first-read fee. */
    Optional<String> requestCapture(String unitRef, long nowTick);
    void completeCapture(String imageId, boolean success, long capturedTick);
}
