package net.ledok.duels_ld;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.List;

/** Runs a task on the server thread a number of ticks from now (e.g. not inside the JOIN event). Dropped at stop. */
public final class Later {
    private record Task(int dueTick, Runnable run) {
    }

    private static final List<Task> TASKS = new ArrayList<>();
    private static boolean registered;

    private Later() {
    }

    public static void init() {
        if (registered) return;
        registered = true;
        ServerTickEvents.END_SERVER_TICK.register(Later::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> TASKS.clear());
    }

    /** Call on the server thread. */
    public static void run(MinecraftServer server, int ticks, Runnable task) {
        TASKS.add(new Task(server.getTickCount() + Math.max(1, ticks), task));
    }

    private static void tick(MinecraftServer server) {
        if (TASKS.isEmpty()) return;
        int now = server.getTickCount();
        List<Task> due = new ArrayList<>();
        TASKS.removeIf(t -> {
            if (t.dueTick() > now) return false;
            due.add(t);
            return true;
        });
        for (Task t : due) {
            try {
                t.run().run();
            } catch (RuntimeException e) {
                DuelsLdMod.LOGGER.error("[Duels] A delayed task failed", e);
            }
        }
    }
}
