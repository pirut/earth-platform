package io.earthplatform.minecraft.cubic.client;

import java.util.ArrayList;
import java.util.List;
import org.lwjgl.opengl.GL32C;

/** Render-thread retirement queue for Apple GL mesh ranges. */
class FarUploadFences {
    private int recovered;
    private boolean signaled;
    private List<Runnable> retired = new ArrayList<>(), fenced = new ArrayList<>();
    private long fence;

    void retire(Runnable release) { retired.add(release); }

    /** Never wait on the GPU. A range removed since the previous fence goes into
     * the next batch and stays unavailable to the allocator until that fence signals. */
    void reclaim(long deadline) {
        if (fence != 0 && !signaled) {
            if (!ready(fence)) return;
            signaled = true;
            delete(fence);
            fence = 0;
        }
        if (signaled) {
            while (recovered < fenced.size() && System.nanoTime() - deadline < 0) {
                fenced.get(recovered++).run();
            }
            if (recovered != fenced.size()) return;
            fenced.clear();
            recovered = 0;
            signaled = false;
        }
        if (!retired.isEmpty()) {
            fence = insert();
            if (fence != 0) {
                var spare = fenced;
                fenced = retired;
                retired = spare;
            }
        }
    }

    long insert() { return GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0); }

    boolean ready(long sync) {
        int status = GL32C.glClientWaitSync(sync, 0, 0);
        return status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED;
    }

    void delete(long sync) { GL32C.glDeleteSync(sync); }

    void close() { if (fence != 0) delete(fence); }
}
