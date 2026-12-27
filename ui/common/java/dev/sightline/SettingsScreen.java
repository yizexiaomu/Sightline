package dev.sightline;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class SettingsScreen extends DialogScreen {
    private static final int PANEL_HEIGHT = 232;
    private static final int ACCENT = 0xFF82E5C2;
    private static final int MUTED = 0xFFB9C8D6;
    private static final int CAUTION = 0xFFFFCA7A;
    private final Screen parent;
    private int left, top, innerWidth;
    private boolean changed;
    private Button aggressive, exhaustive, shadows;
    private boolean advanced;
    private Button gpu,adapt;

    public SettingsScreen(Screen parent) {
        super(label("title"));
        this.parent = parent;
    }

    private static Component label(String suffix, Object... args) {
        return Component.translatable("sightline.settings." + suffix, args);
    }

    @Override protected void init() {
        innerWidth = Math.min(320, width - 32) & ~1;
        left = (width - innerWidth) / 2;
        top = (height - PANEL_HEIGHT) / 2;
        int half = innerWidth / 2 - 2;
        int right = left + half + 4;
        shadows = aggressive = exhaustive = gpu = adapt = null;
        if (advanced) { performance(half,right); return; }
        int y = top + 28;
        DistanceSlider slider = addRenderableWidget(new DistanceSlider(left + 24, y, innerWidth - 48));
        addRenderableWidget(Button.builder(Component.literal("-"), b -> slider.step(-1))
                .bounds(left, y, 20, 20).tooltip(Tooltip.create(label("less"))).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> slider.step(1))
                .bounds(left + innerWidth - 20, y, 20, 20).tooltip(Tooltip.create(label("more"))).build());

        toggle("enabled", left, y + 24, half, () -> Settings.enabled, v -> Settings.enabled = v);
        toggle("terrain", right, y + 24, half, () -> Settings.terrain, v -> Settings.terrain = v);
        toggle("entities", left, y + 47, half, () -> Settings.entities, v -> Settings.entities = v);
        toggle("block_entities", right, y + 47, half, () -> Settings.blockEntities, v -> Settings.blockEntities = v);
        toggle("occlusion", left, y + 70, half, () -> Settings.occlusion, v -> Settings.occlusion = v);
        aggressive = toggle("aggressive", right, y + 70, half, () -> Settings.aggressive, v -> Settings.aggressive = v);
        exhaustive = toggle("exhaustive", left, y + 93, Visibility.flywheelSeen() ? half : innerWidth, () -> Settings.exhaustive, v -> Settings.exhaustive = v);
        if (Visibility.flywheelSeen())
            toggle("machines", right, y + 93, half, () -> Settings.machines, v -> Settings.machines = v);
        aggressive.active = exhaustive.active = Settings.occlusion;

        int workerY = y + 116;
        WorkerSlider workers = addRenderableWidget(new WorkerSlider(left + 24, workerY, innerWidth - 48));
        addRenderableWidget(Button.builder(Component.literal("<"), b -> workers.step(-1))
                .bounds(left, workerY, 20, 20).tooltip(Tooltip.create(label("workers.less"))).build());
        addRenderableWidget(Button.builder(Component.literal(">"), b -> workers.step(1))
                .bounds(left + innerWidth - 20, workerY, 20, 20).tooltip(Tooltip.create(label("workers.more"))).build());

        if (Settings.shadowAvailable) shadowButton(left,top+166,half);
        addRenderableWidget(Button.builder(label("advanced"), b -> {
            advanced=true; rebuildWidgets();
        }).bounds(shadows==null ? left : right,top+166,shadows==null ? innerWidth : half,20)
                .tooltip(Tooltip.create(label("advanced.tip"))).build());

        addRenderableWidget(Button.builder(label("reset"), button -> {
            Settings.reset();
            changed = true;
            rebuildWidgets();
        }).bounds(left, top + 202, half, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(right, top + 202, half, 20).build());
    }

    private void performance(int half,int right) {
        int y=top+30;
        gpu=toggle("gpu",left,y,half,()->Settings.gpuOcclusion,v->Settings.gpuOcclusion=v);
        adapt=toggle("adaptive",right,y,half,()->Settings.adaptive,v->Settings.adaptive=v);
        gpu.active=Settings.occlusion;
        toggle("kinetics",left,y+24,half,()->Settings.machineBoost,v->Settings.machineBoost=v)
                .active=Settings.machines && Visibility.flywheelSeen();
        toggle("pipeline",right,y+24,half,()->Settings.pipelineBoost,v->Settings.pipelineBoost=v)
                .active=Settings.shadowAvailable;
        if (Settings.shadowAvailable) shadowButton(left,y+48,Settings.scaleChanged==null?innerWidth:half);
        if (Settings.scaleChanged!=null) {
            addRenderableWidget(Button.builder(label("scale."+Settings.scalePreset), b->{
                Settings.scalePreset=(Settings.scalePreset+1)%4;
                b.setMessage(label("scale."+Settings.scalePreset)); changed=true;
            }).bounds(shadows==null ? left : right,y+48,shadows==null ? innerWidth : half,20)
                    .tooltip(Tooltip.create(label("scale.tip"))).build());
        }
        if (Settings.shadowAvailable) {
            toggle("light",left,y+72,innerWidth,()->Settings.lightReuse,v->Settings.lightReuse=v);
        }
        addRenderableWidget(Button.builder(label("general"),b->{advanced=false;rebuildWidgets();})
                .bounds(left,top+202,half,20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE,b->onClose())
                .bounds(right,top+202,half,20).build());
    }
    private void shadowButton(int x,int y,int w) {
        shadows=addRenderableWidget(Button.builder(shadowCaption(),b->{
            int mode=(shadowMode()+1)%4;
            Settings.wallBoost=mode!=0;
            Settings.stationaryShadows=mode>=2;
            Settings.dynamicShadows=mode==3;
            b.setMessage(shadowCaption()); changed=true;
        }).bounds(x,y,w,20).tooltip(Tooltip.create(label("shadow.tip"))).build());
        shadows.active=Settings.occlusion;
    }
    private static int shadowMode() {
        return !Settings.wallBoost ? 0 : !Settings.stationaryShadows ? 1 : Settings.dynamicShadows ? 3 : 2;
    }
    private static Component shadowCaption() {
        int mode=shadowMode();
        return label("shadow."+mode).copy().withStyle(style->style.withColor(
                (mode==0 ? MUTED : mode==1 ? ACCENT : CAUTION) & 0xFFFFFF));
    }
    private Button toggle(String key, int x, int y, int width, BooleanSupplier get, Consumer<Boolean> set) {
        return addRenderableWidget(Button.builder(toggleLabel(key, get.getAsBoolean()), button -> {
            boolean next = !get.getAsBoolean();
            set.accept(next);
            changed = true;
            button.setMessage(toggleLabel(key, next));
            if (aggressive!=null) aggressive.active = exhaustive.active = Settings.occlusion;
            if (shadows != null) shadows.active = Settings.occlusion;
        }).bounds(x, y, width, 20).tooltip(Tooltip.create(label(key + ".tip"))).build());
    }

    private static Component toggleLabel(String key, boolean on) {
        boolean caution = key.equals("aggressive") || key.equals("exhaustive") || key.equals("wall_boost") || key.equals("light");
        int color = !on ? MUTED : caution ? CAUTION : ACCENT;
        Component state = (on ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF)
                .copy().withStyle(style -> style.withColor(color & 0xFFFFFF));
        return label(key, state);
    }

    @Override protected void drawPanel(GuiGraphics graphics) {
        int right = left + innerWidth;
        graphics.fill(left - 10, top, right + 10, top + PANEL_HEIGHT, 0xE5111924);
        graphics.fill(left - 10, top, right + 10, top + 2, Settings.enabled ? ACCENT : MUTED);
        Component heading=advanced ? label("performance") : title;
        graphics.drawString(font, heading, left, top + 9, 0xFFFFFFFF);
        Component status = label(Settings.enabled ? "live" : "disabled");
        String backends=Visibility.rendererLabel();
        int lo=left+font.width(heading)+5, hi=right-font.width(status)-5;
        if (!backends.isEmpty() && font.width(backends)<=hi-lo)
            graphics.drawCenteredString(font,backends,(lo+hi)/2,top+9,MUTED);
        graphics.drawString(font, status, right - font.width(status), top + 9, Settings.enabled ? ACCENT : MUTED);
        graphics.fill(left, top + 22, right, top + 23, 0x7057687B);
        if (advanced) {
            graphics.fill(left,top+128,right,top+129,0x7057687B);

            String state=!Settings.enabled || !Settings.occlusion || !Settings.gpuOcclusion ? "off" : GpuOcclusion.indicator();
            row(graphics,"depth",label("depth."+state),135);
            row(graphics,"gpuCount",Component.literal(Long.toString(GpuOcclusion.hitCount())),150);
            row(graphics,"budget",label("budget."+AdaptiveCulling.indicator()),165);
            row(graphics,"saved",Component.literal(Long.toString(AdaptiveCulling.savedCount())),180);
        } else {
            String stats=minecraft.level==null?label("no_world").getString():Visibility.stats();
            graphics.drawCenteredString(font,font.plainSubstrByWidth(stats,innerWidth),width/2,top+190,ACCENT);
        }
    }
    private void row(GuiGraphics g,String key,Component value,int y) {
        g.drawString(font,label(key),left,top+y,0xFFE7EDF3);
        g.drawString(font,value,left+innerWidth-font.width(value),top+y,ACCENT);
    }

    @Override public void onClose() { minecraft.setScreen(parent); }

    @Override public void removed() {
        if (changed) Settings.save();
        changed = false;
        super.removed();
    }

    private final class WorkerSlider extends AbstractSliderButton {
        private static final int SPAN = Settings.MAX_WORKERS + 1;

        WorkerSlider(int x, int y, int width) {
            super(x, y, width, 20, Component.empty(), normalize(Settings.workers));
            setTooltip(Tooltip.create(label("workers.tip")));
            updateMessage();
        }

        private static double normalize(int workers) {
            return (workers + 1) / (double) SPAN;
        }

        void step(int direction) {
            int next = Math.max(-1, Math.min(Settings.MAX_WORKERS, Settings.workers + direction));
            value = normalize(next);
            applyValue();
            updateMessage();
        }

        @Override protected void applyValue() {
            Settings.workers = (int)Math.round(value * SPAN) - 1;
            changed = true;
        }

        @Override protected void updateMessage() {
            int requested = Settings.workers;
            int effective = ParallelCulling.workerCount(requested);
            if (requested < 0) setMessage(label("workers.sync"));
            else if (requested == 0) setMessage(label("workers.auto", effective));
            else if (requested == effective) setMessage(label("workers.count", requested));
            else setMessage(label("workers.limited", requested, effective));
        }
    }

    private final class DistanceSlider extends AbstractSliderButton {
        private static final int END = Settings.MAX_DISTANCE + 1;
        private static final int SPAN = END - Settings.MIN_DISTANCE;

        DistanceSlider(int x, int y, int width) {
            super(x, y, width, 20, Component.empty(), normalize(Settings.distance == 0 ? END : Settings.distance));
            setTooltip(Tooltip.create(label("distance.tip")));
            updateMessage();
        }

        private static double normalize(int distance) {
            return (distance - Settings.MIN_DISTANCE) / (double) SPAN;
        }

        void step(int direction) {
            int current = Settings.distance == 0 ? END : Settings.distance;
            value = normalize(Math.max(Settings.MIN_DISTANCE, Math.min(END, current + direction)));
            applyValue();
            updateMessage();
        }

        @Override protected void applyValue() {
            int blocks = Settings.MIN_DISTANCE + (int)Math.round(value * SPAN);
            Settings.distance = blocks == END ? 0 : blocks;
            changed = true;
        }

        @Override protected void updateMessage() {
            setMessage(Settings.distance == 0 ? label("unlimited") : label("distance", Settings.distance));
        }
    }
}
