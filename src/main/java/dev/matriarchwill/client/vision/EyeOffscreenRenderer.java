package dev.matriarchwill.client.vision;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.matriarchwill.vision.VisionDesk;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import static dev.matriarchwill.vision.VisionDesk.HEIGHT;
import static dev.matriarchwill.vision.VisionDesk.WIDTH;

/** Integrated client, render END only. No GUI, hands, block selection or entity-outline pass. */
public final class EyeOffscreenRenderer {
    // These two vanilla world-debug layers render even outside the HUD. Fail closed on inaccessible state.
    private static boolean debugLayer(Object renderer, Class<?> fieldType) {
        try {
            for (Field f : renderer.getClass().getDeclaredFields()) {
                if (f.getType() != fieldType) continue;
                if (!f.trySetAccessible()) return true;
                return fieldType == boolean.class ? f.getBoolean(renderer) : !((Map<?, ?>) f.get(renderer)).isEmpty();
            }
        } catch (ReflectiveOperationException | RuntimeException unsafe) { return true; }
        return true;
    }

    public boolean render(VisionDesk.Job job, float partialTick) throws IOException {
        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        var level = mc.level;
        var eye = job.eye();
        if (level == null || mc.player == null || !mc.hasSingleplayerServer()
                || !level.dimension().location().toString().equals(eye.dimension())
                || !(level.getEntity(eye.entityId()) instanceof LivingEntity entity)
                || !entity.getUUID().equals(eye.incarnation()) || !entity.isAlive()
                || level.getChunkSource().getChunk(entity.chunkPosition().x, entity.chunkPosition().z,
                        net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null || Minecraft.useShaderTransparency()
                || debugLayer(mc.debugRenderer, boolean.class)
                || debugLayer(mc.debugRenderer.gameTestDebugRenderer, Map.class)) return false;

        // A newly constructed camera has zero smoothed eye height until it has ticked.
        var camera = new Camera() {
            void alignEyes() { setPosition(entity.getEyePosition(partialTick)); }
        };
        camera.setup(level, entity, false, false, partialTick);
        camera.alignEyes();
        PoseStack pose = new PoseStack();
        pose.mulPose(Axis.XP.rotationDegrees(camera.getXRot()));
        pose.mulPose(Axis.YP.rotationDegrees(camera.getYRot() + 180));
        var game = mc.gameRenderer;
        Matrix4f projection = game.getProjectionMatrix(70.0);
        projection.m00(projection.m11() * HEIGHT / WIDTH);

        var main = mc.getMainRenderTarget();
        int framebuffer = main.frameBufferId;
        int width = main.viewWidth, height = main.viewHeight;
        var previousProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting = RenderSystem.getVertexSorting();
        var modelView = RenderSystem.getModelViewStack();
        boolean gui = mc.options.hideGui, debug = mc.options.renderDebug;
        boolean boxes = mc.getEntityRenderDispatcher().shouldRenderHitBoxes();
        boolean panorama = game.isPanoramicMode();
        float[] color = RenderSystem.getShaderColor().clone();
        TextureTarget target = null;
        modelView.pushPose();
        try {
            target = new TextureTarget(640, 360, true, false);
            // LevelRenderer rebinds the main framebuffer mid-pass. Route those binds to our FBO too.
            main.frameBufferId = target.frameBufferId;
            main.viewWidth = WIDTH;
            main.viewHeight = HEIGHT;
            target.bindWrite(true);
            mc.options.hideGui = true;
            mc.options.renderDebug = false;
            game.setPanoramicMode(true);
            mc.getEntityRenderDispatcher().setRenderHitBoxes(false);
            modelView.setIdentity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setShaderColor(1, 1, 1, 1);
            RenderSystem.enableDepthTest();
            game.resetProjectionMatrix(projection);
            mc.levelRenderer.prepareCullFrustum(pose, camera.getPosition(), projection);
            mc.levelRenderer.renderLevel(pose, partialTick, System.nanoTime(), false, camera,
                    game, game.lightTexture(), projection);
            target.bindWrite(true);
            RenderSystem.colorMask(false, false, false, true);
            RenderSystem.clearColor(0, 0, 0, 1);
            RenderSystem.clear(0x4000, false);
            RenderSystem.colorMask(true, true, true, true);
            target.bindRead();
            try (NativeImage png = new NativeImage(WIDTH, HEIGHT, false)) {
                png.downloadTexture(0, false);
                png.flipY();
                png.writeToFile(job.output());
            }
            return true;
        } finally {
            main.frameBufferId = framebuffer;
            main.viewWidth = width;
            main.viewHeight = height;
            mc.options.hideGui = gui;
            mc.options.renderDebug = debug;
            game.setPanoramicMode(panorama);
            mc.getEntityRenderDispatcher().setRenderHitBoxes(boxes);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(previousProjection, sorting);
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            try {
                if (target != null) target.destroyBuffers();
            } finally { main.bindWrite(true); }
            mc.getEntityRenderDispatcher().prepare(level, game.getMainCamera(), mc.crosshairPickEntity);
            mc.getBlockEntityRenderDispatcher().prepare(level, game.getMainCamera(), mc.hitResult);
        }
    }
}
