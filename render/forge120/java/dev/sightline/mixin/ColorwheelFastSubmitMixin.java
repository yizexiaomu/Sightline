package dev.sightline.mixin;

import dev.djefrey.colorwheel.instancing.ClrwlInstancedDraw;
import dev.djefrey.colorwheel.instancing.ClrwlInstancedDrawManager;
import dev.sightline.ColorwheelDraw;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.instancing.ClrwlInstancedDrawManager", remap = false)
abstract class ColorwheelFastSubmitMixin {
    @Shadow @Final private List<ClrwlInstancedDraw> solidDraws;
    @Shadow @Final private List<ClrwlInstancedDraw> translucentDraws;
    @Shadow @Final private List<ClrwlInstancedDraw> oitDraws;
    @Unique private long sightline$pass;
    @Unique private ColorwheelDraw.Filter sightline$solid;
    @Unique private ColorwheelDraw.Filter sightline$translucent;
    @Unique private ColorwheelDraw.Filter sightline$oit;

    @Inject(method = {"renderSolid", "renderTranslucent"}, at = @At("HEAD"),
            require = 0, expect = 0, remap = false)
    private void sightline$startListPass(CallbackInfo ci) { sightline$pass++; }

    // The renderer only reads these lists here. Present the filtered view even to the initial
    // isEmpty checks, so a fully hidden pass exits before VAO, material, shader and OIT setup.
    @Redirect(method = "renderSolid", at = @At(value = "FIELD",
            target = "Ldev/djefrey/colorwheel/instancing/ClrwlInstancedDrawManager;solidDraws:Ljava/util/List;"),
            require = 0, expect = 0, remap = false)
    private List<ClrwlInstancedDraw> sightline$solidDraws(ClrwlInstancedDrawManager manager) {
        if (sightline$solid == null) sightline$solid = new ColorwheelDraw.Filter();
        return sightline$solid.select(solidDraws, sightline$pass);
    }

    @Redirect(method = "renderTranslucent", at = @At(value = "FIELD",
            target = "Ldev/djefrey/colorwheel/instancing/ClrwlInstancedDrawManager;translucentDraws:Ljava/util/List;"),
            require = 0, expect = 0, remap = false)
    private List<ClrwlInstancedDraw> sightline$translucentDraws(ClrwlInstancedDrawManager manager) {
        if (sightline$translucent == null) sightline$translucent = new ColorwheelDraw.Filter();
        return sightline$translucent.select(translucentDraws, sightline$pass);
    }

    @Redirect(method = {"renderTranslucent", "submitOitDraws"}, at = @At(value = "FIELD",
            target = "Ldev/djefrey/colorwheel/instancing/ClrwlInstancedDrawManager;oitDraws:Ljava/util/List;"),
            require = 0, expect = 0, remap = false)
    private List<ClrwlInstancedDraw> sightline$oitDraws(ClrwlInstancedDrawManager manager) {
        if (sightline$oit == null) sightline$oit = new ColorwheelDraw.Filter();
        return sightline$oit.select(oitDraws, sightline$pass);
    }
}
