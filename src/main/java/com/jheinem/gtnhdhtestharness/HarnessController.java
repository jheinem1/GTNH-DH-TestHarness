package com.jheinem.gtnhdhtestharness;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Properties;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import org.lwjgl.opengl.GL11;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

public class HarnessController {

    private static final String WORLD_NAME = "DH_Auto_Test";
    private static final long WORLD_SEED = 726384921337L;
    private static final int START_DELAY_TICKS = 200;
    private static final int STEP_TICKS = 160;
    private static final int SETTLE_TICKS = 80;

    private final Minecraft mc = Minecraft.getMinecraft();
    private final String caseId = System.getProperty("gtnhDhHarness.caseId", "manual");
    private final File outputDir = getOutputDir();
    private final File eventFile = new File(outputDir, "events.jsonl");
    private final RoutePoint[] route = buildRoute();

    private BufferedWriter events;
    private boolean launchedWorld;
    private boolean routeStarted;
    private boolean complete;
    private boolean sawClientTick;
    private boolean emittedTickSource;
    private int menuWaitTicks;
    private int ticksInWorld;
    private int routeIndex;
    private int routeTick;
    private int finishTicks;
    private long lastTelemetryNanos = System.nanoTime();
    private long lastRenderPumpNanos;
    private double fpsEstimate;

    public HarnessController() {
        writeSchedulerMarker("CONSTRUCTOR_STARTED");
        Thread scheduler = new Thread(new Runnable() {

            @Override
            public void run() {
                runScheduler();
            }
        }, "GTNH-DH-Harness-Scheduler");
        scheduler.setDaemon(true);
        scheduler.start();
        GtnhDhTestHarness.LOG.info("GTNH DH harness controller constructed for case {} at {}", caseId, outputDir);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || complete) {
            return;
        }
        sawClientTick = true;
        pump("client");
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || complete || sawClientTick) {
            return;
        }

        long now = System.nanoTime();
        if (now - lastRenderPumpNanos < 50000000L) {
            return;
        }
        lastRenderPumpNanos = now;
        pump("render");
    }

    private void runScheduler() {
        writeSchedulerMarker("SCHEDULER_STARTED");
        while (!complete) {
            try {
                Thread.sleep(50L);
                mc.func_152344_a(new Runnable() {

                    @Override
                    public void run() {
                        if (!complete) {
                            pump("scheduled");
                        }
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                return;
            } catch (Throwable t) {
                GtnhDhTestHarness.LOG.error("Harness scheduler failure", t);
                complete = true;
                return;
            }
        }
    }

    private void pump(String tickSource) {
        try {
            ensureOutput();
            if (!emittedTickSource) {
                emittedTickSource = true;
                emit("TICK_SOURCE", "source", tickSource);
            }
            if (mc.theWorld == null || mc.thePlayer == null) {
                launchWorldFromMenu();
                return;
            }

            closeInWorldScreen();
            configurePlayer(mc.thePlayer);
            ticksInWorld++;
            updateFpsEstimate();

            if (!routeStarted) {
                if (ticksInWorld >= START_DELAY_TICKS) {
                    routeStarted = true;
                    routeIndex = 0;
                    routeTick = 0;
                    emit("START_ROUTE", "routePoints", Integer.toString(route.length));
                } else if (ticksInWorld % 40 == 0) {
                    emit("WAITING_FOR_WORLD", "remainingTicks", Integer.toString(START_DELAY_TICKS - ticksInWorld));
                }
                return;
            }

            runRouteTick();
        } catch (Throwable t) {
            GtnhDhTestHarness.LOG.error("Harness failure", t);
            try {
                emit("HARNESS_ERROR", "error", t.toString());
                writeResult("FAIL", t.toString());
            } catch (IOException ignored) {
                // Keep original failure visible in the Minecraft log.
            }
            complete = true;
            requestShutdown();
        }
    }

    private void writeSchedulerMarker(String name) {
        try {
            if (!outputDir.isDirectory() && !outputDir.mkdirs()) {
                return;
            }
            new File(outputDir, name).createNewFile();
        } catch (IOException e) {
            GtnhDhTestHarness.LOG.warn("Unable to write harness marker {}", name, e);
        }
    }

    private void launchWorldFromMenu() throws IOException {
        GuiScreen screen = mc.currentScreen;
        if (launchedWorld || screen == null) {
            return;
        }

        menuWaitTicks++;
        if (menuWaitTicks < 20) {
            if (menuWaitTicks == 1 || menuWaitTicks % 10 == 0) {
                emit(
                    "WAITING_FOR_MENU",
                    "screen",
                    screen.getClass()
                        .getName());
            }
            return;
        }

        launchedWorld = true;
        emit(
            "LAUNCH_WORLD",
            "screen",
            screen.getClass()
                .getName());
        WorldSettings settings = new WorldSettings(
            WORLD_SEED,
            WorldSettings.GameType.CREATIVE,
            true,
            false,
            WorldType.DEFAULT);
        settings.enableCommands();
        mc.launchIntegratedServer(WORLD_NAME, WORLD_NAME, settings);
    }

    private void runRouteTick() throws IOException {
        if (routeIndex >= route.length) {
            finishTicks++;
            if (finishTicks == 1) {
                emit("ROUTE_COMPLETE", "points", Integer.toString(route.length));
            }
            if (finishTicks >= 100) {
                writeResult("PASS", "COMPLETE");
                new File(outputDir, "COMPLETE").createNewFile();
                complete = true;
                requestShutdown();
            }
            return;
        }

        RoutePoint point = route[routeIndex];
        if (routeTick == 0) {
            movePlayer(point);
            emit("CHECKPOINT_ENTER", "checkpoint", point.name);
        }

        if (routeTick == SETTLE_TICKS) {
            captureScreenshot(point.name);
            emit("CHECKPOINT_CAPTURED", "checkpoint", point.name);
        }

        if (routeTick % 40 == 0) {
            emit("TELEMETRY", "checkpoint", point.name);
        }

        routeTick++;
        if (routeTick >= STEP_TICKS) {
            routeIndex++;
            routeTick = 0;
        }
    }

    private void movePlayer(RoutePoint point) {
        EntityPlayer player = mc.thePlayer;
        player.rotationYaw = point.yaw;
        player.rotationPitch = point.pitch;
        player.setPositionAndUpdate(point.x, point.y, point.z);
        player.motionX = 0.0D;
        player.motionY = 0.0D;
        player.motionZ = 0.0D;
    }

    private void closeInWorldScreen() throws IOException {
        if (mc.currentScreen == null) {
            return;
        }
        emit(
            "CLOSE_SCREEN",
            "screen",
            mc.currentScreen.getClass()
                .getName());
        mc.displayGuiScreen(null);
        mc.setIngameFocus();
    }

    private void configurePlayer(EntityPlayer player) {
        mc.gameSettings.pauseOnLostFocus = false;
        player.capabilities.allowFlying = true;
        player.capabilities.isFlying = true;
        player.capabilities.disableDamage = true;
        player.capabilities.setFlySpeed(0.16F);
        player.sendPlayerAbilities();
        mc.gameSettings.thirdPersonView = 0;
    }

    private void captureScreenshot(String checkpoint) throws IOException {
        Framebuffer framebuffer = mc.getFramebuffer();
        ScreenShotHelper.saveScreenshot(outputDir, checkpoint + ".png", mc.displayWidth, mc.displayHeight, framebuffer);
    }

    private void ensureOutput() throws IOException {
        if (events != null) {
            return;
        }
        if (!outputDir.isDirectory() && !outputDir.mkdirs()) {
            throw new IOException("Failed to create output directory: " + outputDir);
        }
        events = new BufferedWriter(new FileWriter(eventFile, true));
        emit("HARNESS_READY", "version", Tags.VERSION);
    }

    private void emit(String event, String extraKey, String extraValue) throws IOException {
        StringBuilder json = baseEvent(event);
        if (extraKey != null) {
            json.append(",\"")
                .append(json(extraKey))
                .append("\":\"")
                .append(json(extraValue))
                .append("\"");
        }
        json.append('}');
        events.write(json.toString());
        events.newLine();
        events.flush();
    }

    private StringBuilder baseEvent(String event) {
        Runtime runtime = Runtime.getRuntime();
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        StringBuilder json = new StringBuilder(512);
        json.append('{');
        json.append("\"event\":\"")
            .append(json(event))
            .append('"');
        json.append(",\"caseId\":\"")
            .append(json(caseId))
            .append('"');
        json.append(",\"tick\":")
            .append(ticksInWorld);
        json.append(",\"routeIndex\":")
            .append(routeIndex);
        if (mc.thePlayer != null) {
            json.append(",\"dimension\":")
                .append(mc.thePlayer.dimension);
            json.append(",\"x\":")
                .append(format(mc.thePlayer.posX));
            json.append(",\"y\":")
                .append(format(mc.thePlayer.posY));
            json.append(",\"z\":")
                .append(format(mc.thePlayer.posZ));
            json.append(",\"yaw\":")
                .append(format(mc.thePlayer.rotationYaw));
            json.append(",\"pitch\":")
                .append(format(mc.thePlayer.rotationPitch));
        }
        json.append(",\"fpsEstimate\":")
            .append(format(fpsEstimate));
        json.append(",\"heapUsedBytes\":")
            .append(heapUsed);
        json.append(",\"glErrorCount\":")
            .append(drainGlErrors());
        json.append(",\"shadersEnabled\":")
            .append(readShadersEnabled());
        json.append(",\"dhConfigSha256\":\"")
            .append(json(hashConfig("DistantHorizons.toml")))
            .append('"');
        json.append(",\"latestLogBytes\":")
            .append(logLength("latest.log"));
        json.append(",\"fmlClientLogBytes\":")
            .append(logLength("fml-client-latest.log"));
        return json;
    }

    private void writeResult(String status, String detail) throws IOException {
        BufferedWriter writer = new BufferedWriter(new FileWriter(new File(outputDir, "result.json")));
        try {
            StringBuilder json = baseEvent("RESULT");
            json.append(",\"status\":\"")
                .append(json(status))
                .append('"');
            json.append(",\"detail\":\"")
                .append(json(detail))
                .append("\"}");
            writer.write(json.toString());
            writer.newLine();
        } finally {
            writer.close();
        }
        emit(status, "detail", detail);
        events.close();
        events = null;
    }

    private void requestShutdown() {
        try {
            mc.shutdown();
        } catch (Throwable t) {
            GtnhDhTestHarness.LOG.warn("Unable to request Minecraft shutdown from harness", t);
        }
    }

    private void updateFpsEstimate() {
        long now = System.nanoTime();
        long delta = now - lastTelemetryNanos;
        if (delta > 0L) {
            double current = 1000000000.0D / delta;
            fpsEstimate = fpsEstimate == 0.0D ? current : (fpsEstimate * 0.9D) + (current * 0.1D);
        }
        lastTelemetryNanos = now;
    }

    private int drainGlErrors() {
        int count = 0;
        while (count < 32 && GL11.glGetError() != GL11.GL_NO_ERROR) {
            count++;
        }
        return count;
    }

    private boolean readShadersEnabled() {
        File file = new File(mc.mcDataDir, "config/shaders.properties");
        Properties properties = new Properties();
        FileInputStream input = null;
        try {
            input = new FileInputStream(file);
            properties.load(input);
            return Boolean.parseBoolean(properties.getProperty("enableShaders", "false"));
        } catch (IOException e) {
            return false;
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {}
            }
        }
    }

    private String hashConfig(String name) {
        File file = new File(mc.mcDataDir, "config/" + name);
        if (!file.isFile()) {
            return "missing";
        }
        FileInputStream input = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            input = new FileInputStream(file);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            return hex(digest.digest());
        } catch (IOException e) {
            return "io-error:" + e.getClass()
                .getSimpleName();
        } catch (NoSuchAlgorithmException e) {
            return "sha256-unavailable";
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {}
            }
        }
    }

    private long logLength(String name) {
        File file = new File(mc.mcDataDir, "logs/" + name);
        return file.isFile() ? file.length() : -1L;
    }

    private File getOutputDir() {
        String explicit = System.getProperty("gtnhDhHarness.outputDir");
        if (explicit != null && explicit.trim()
            .length() > 0) {
            return new File(explicit);
        }
        return new File(mc.mcDataDir, "gtnh-dh-harness/" + caseId);
    }

    private static RoutePoint[] buildRoute() {
        return new RoutePoint[] { new RoutePoint("spawn_high_north", 0.5D, 180.0D, 0.5D, 0.0F, 24.0F),
            new RoutePoint("north_512", 0.5D, 180.0D, -512.5D, 0.0F, 22.0F),
            new RoutePoint("east_512", 512.5D, 180.0D, -512.5D, 90.0F, 22.0F),
            new RoutePoint("return_spawn", 0.5D, 160.0D, 0.5D, 180.0F, 30.0F),
            new RoutePoint("low_altitude", 48.5D, 42.0D, 48.5D, 45.0F, 5.0F),
            new RoutePoint("final_horizon", -256.5D, 190.0D, 256.5D, -45.0F, 20.0F) };
    }

    private static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        char[] hex = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xFF;
            chars[i * 2] = hex[value >>> 4];
            chars[(i * 2) + 1] = hex[value & 0x0F];
        }
        return new String(chars);
    }

    private static String json(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static final class RoutePoint {

        final String name;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;

        RoutePoint(String name, double x, double y, double z, float yaw, float pitch) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }
}
