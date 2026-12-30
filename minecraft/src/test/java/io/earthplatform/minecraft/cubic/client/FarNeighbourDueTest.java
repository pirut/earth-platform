package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The tick a column's neighbour is due a new mesh when the column arrives. */
class FarNeighbourDueTest {
    private static final int TICK = 1000;
    private Minecraft before;
    private FarRenderer renderer;

    @BeforeEach void open() throws Exception {
        before = FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderer = FarRendererFixture.renderer();
        FarRendererFixture.set(FarRenderer.class, renderer, "ticks", TICK);
    }

    @AfterEach void close() throws Exception { FarRendererFixture.game(before); }

    private static void set(Object column, String name, Object value) throws Exception {
        FarRendererFixture.set(FarRenderer.Column.class, column, name, value);
    }

    /** A column as far as the rule reads one, made without its mesh data. */
    private static FarRenderer.Column column(boolean meshed, boolean preview, int due) throws Exception {
        Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var column = (FarRenderer.Column) ((sun.misc.Unsafe) field.get(null)).allocateInstance(FarRenderer.Column.class);
        set(column, "meshed", meshed);
        set(column, "preview", preview);
        set(column, "due", due);
        return column;
    }

    private int due(boolean preview, boolean meshed, int due) throws Throwable {
        // By handle: reflecting over the renderer's methods would load the mixin interfaces some of them take.
        MethodHandle rule = MethodHandles.privateLookupIn(FarRenderer.class, MethodHandles.lookup()).findVirtual(FarRenderer.class,
                "scheduleNeighbour", MethodType.methodType(void.class, FarRenderer.Column.class, FarRenderer.Column.class));
        FarRenderer.Column neighbour = column(meshed, false, due);
        rule.invoke(renderer, column(false, preview, -1), neighbour);
        Field field = FarRenderer.Column.class.getDeclaredField("due");
        field.setAccessible(true);
        return field.getInt(neighbour);
    }

    @Test void onATick() throws Throwable { check(TICK); }

    @Test void betweenTicksCountsFromTheNextOne() throws Throwable {
        FarRendererFixture.set(FarRenderer.class, renderer, "betweenTicks", true);
        check(TICK + 1);
    }

    private void check(int now) throws Throwable {
        assertEquals(now + 3, due(false, true, -1), "a real arrival");
        assertEquals(now + 8, due(true, true, -1), "a preview");
        assertEquals(now + 3, due(false, true, now + 8), "a real arrival brings a later one forward");
        assertEquals(now + 1, due(false, true, now + 1), "already due earlier");
        assertEquals(now + 1, due(true, true, now + 1), "already due earlier than a preview asks");
        assertEquals(now, due(false, false, -1), "unmeshed, not yet due");
        assertEquals(now + 200, due(false, false, now + 200), "a failed one keeps its retry");
        assertEquals(now + 200, due(true, false, now + 200), "a failed one keeps its retry under a preview");
    }
}
