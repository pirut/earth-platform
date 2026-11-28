package io.earthplatform.minecraft.cubic.play.client;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

/** Shared native 1.20.1 config editor; changes stay local until Save is pressed. */
public final class EarthConfigScreen extends Screen {
    private final Screen parent;
    private final List<Setting> settings = new ArrayList<>();
    private SettingsList list;
    private Button save;

    private EarthConfigScreen(Screen parent) {
        super(Component.literal("Earth Platform settings"));
        this.parent = parent;
        collect(EarthConfig.CLIENT_SPEC, EarthConfig.CLIENT_SPEC.getValues(), "Client");
        collect(EarthConfig.COMMON_SPEC, EarthConfig.COMMON_SPEC.getValues(), "Common");
    }

    public static Screen create(Screen parent) { return new EarthConfigScreen(parent); }

    private void collect(ForgeConfigSpec spec, UnmodifiableConfig config, String group) {
        config.valueMap().forEach((key, value) -> {
            if (value instanceof ForgeConfigSpec.ConfigValue<?> entry) settings.add(new Setting(spec, entry, group + " / " + key));
            else if (value instanceof UnmodifiableConfig child) collect(spec, child, group + " / " + key);
        });
    }

    @Override protected void init() {
        list = addRenderableWidget(new SettingsList());
        for (Setting setting : settings) list.add(setting);
        save = addRenderableWidget(Button.builder(Component.literal("Save"), button -> save())
                .bounds(width / 2 - 155, height - 28, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Reset to Defaults"), button -> {
            settings.forEach(setting -> setting.pending = setting.value.getDefault());
            rebuildWidgets();
        }).bounds(width / 2 - 50, height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(width / 2 + 105, height - 28, 50, 20).build());
        validate();
    }

    private void validate() { if (save != null) save.active = settings.stream().allMatch(Setting::valid); }

    private void save() {
        if (!settings.stream().allMatch(Setting::valid)) return;
        // A spec whose file is not loaded (the common one before a world, on some launchers) can't be set or
        // saved; Forge throws. Its settings keep their pending values for when it is.
        for (Setting setting : settings) if (setting.spec.isLoaded()) setting.write();
        for (ForgeConfigSpec spec : List.of(EarthConfig.CLIENT_SPEC, EarthConfig.COMMON_SPEC)) {
            if (!spec.isLoaded()) continue;
            spec.save();
            EarthConfig.apply(spec);
        }
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        renderBackground(gui);
        super.render(gui, mouseX, mouseY, partialTick);
        gui.drawCenteredString(font, title, width / 2, 10, 0xffffff);
    }

    private final class SettingsList extends ContainerObjectSelectionList<Row> {
        SettingsList() { super(EarthConfigScreen.this.minecraft, EarthConfigScreen.this.width, EarthConfigScreen.this.height, 28, EarthConfigScreen.this.height - 36, 42); }
        void add(Setting setting) { addEntry(new Row(setting)); }
        @Override public int getRowWidth() { return Math.min(600, EarthConfigScreen.this.width - 30); }
        @Override protected int getScrollbarPosition() { return width / 2 + getRowWidth() / 2; }
    }

    private final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final Setting setting;
        private final AbstractWidget control;
        Row(Setting setting) {
            this.setting = setting;
            if (setting.pending instanceof Boolean || setting.pending instanceof Enum<?>) {
                control = Button.builder(Component.literal(setting.pending.toString()), button -> {
                    if (setting.pending instanceof Boolean value) setting.pending = !value;
                    else {
                        Enum<?> value = (Enum<?>) setting.pending;
                        Object[] values = value.getDeclaringClass().getEnumConstants();
                        setting.pending = values[(value.ordinal() + 1) % values.length];
                    }
                    button.setMessage(Component.literal(setting.pending.toString()));
                    validate();
                }).bounds(0, 0, 180, 20).build();
            } else {
                EditBox box = new EditBox(font, 0, 0, 180, 20, Component.literal(setting.label));
                box.setMaxLength(1024);
                box.setValue(setting.pending instanceof List<?> items ? joined(items) : String.valueOf(setting.pending));
                box.setResponder(text -> {
                    try {
                        Object defaultValue = setting.value.getDefault();
                        if (defaultValue instanceof List<?> items) setting.pending = listOf(text, items);
                        else if (defaultValue instanceof Integer) setting.pending = Integer.valueOf(text);
                        else if (defaultValue instanceof Double) setting.pending = Double.valueOf(text);
                        else if (defaultValue instanceof Long) setting.pending = Long.valueOf(text);
                        else setting.pending = text;
                    } catch (NumberFormatException invalid) { setting.pending = text; }
                    box.setTextColor(setting.valid() ? 0xffffff : 0xff5555);
                    validate();
                });
                control = box;
            }
            ForgeConfigSpec.ValueSpec valueSpec = setting.spec.getSpec().get(setting.value.getPath());
            String comment = valueSpec.getComment();
            if (comment != null) control.setTooltip(Tooltip.create(Component.literal(comment)));
        }
        @Override public void render(GuiGraphics gui, int index, int top, int left, int rowWidth, int rowHeight, int mouseX, int mouseY, boolean hovered, float partialTick) {
            gui.drawString(font, font.plainSubstrByWidth(setting.title(), rowWidth - 8), left + 4, top + 2, 0xffffff);
            control.setX(left + 4);
            control.setY(top + 15);
            control.render(gui, mouseX, mouseY, partialTick);
        }
        @Override public List<? extends GuiEventListener> children() { return List.of(control); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(control); }
    }

    /** A list setting as one line to edit: its items, comma separated. */
    private static String joined(List<?> items) {
        return String.join(", ", items.stream().map(String::valueOf).toList());
    }

    /**
     * A comma-separated line back as a list, its items numbers when the default list's are (else text), so
     * the setting's own check sees the types it expects. An item that is not a number stays text and fails it.
     */
    private static List<Object> listOf(String text, List<?> defaults) {
        Object kind = defaults.isEmpty() ? "" : defaults.get(0);
        List<Object> items = new ArrayList<>();
        for (String part : text.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) continue;
            try {
                if (kind instanceof Integer) items.add(Integer.valueOf(item));
                else if (kind instanceof Long) items.add(Long.valueOf(item));
                else if (kind instanceof Double) items.add(Double.valueOf(item));
                else items.add(item);
            } catch (NumberFormatException invalid) { items.add(item); }
        }
        return items;
    }

    private static final class Setting {
        final ForgeConfigSpec spec;
        final ForgeConfigSpec.ConfigValue<?> value;
        final String label;
        Object pending;
        Setting(ForgeConfigSpec spec, ForgeConfigSpec.ConfigValue<?> value, String label) {
            this.spec = spec;
            this.value = value;
            this.label = label;
            pending = spec.isLoaded() ? value.get() : value.getDefault();
        }
        String title() {
            ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(value.getPath());
            String key = rule.getTranslationKey();
            String name = key == null ? label : Component.translatable(key).getString();
            return (spec == EarthConfig.CLIENT_SPEC ? "Client: " : "Common: ") + name
                    + (rule.needsWorldRestart() ? " (restart)" : "");
        }
        boolean valid() {
            ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(value.getPath());
            return rule.test(pending);
        }
        @SuppressWarnings({"rawtypes", "unchecked"}) void write() { ((ForgeConfigSpec.ConfigValue) value).set(pending); }
    }
}
