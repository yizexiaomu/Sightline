package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.sightline.FlywheelContraptions;
import net.minecraft.world.entity.Entity;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.render.ContraptionVisual", remap = false)
abstract class FlywheelContraptionMixin {
    @Shadow @Final protected VisualEmbedding embedding;
    @Shadow @Final private PoseStack contraptionMatrix;
    @Shadow protected TransformedInstance structure;
    @Unique private FlywheelContraptions.Owner sightline$owner;
    @Unique private Vector4fc sightline$sphere;

    @ModifyArg(method = "setupStructure", index = 1, at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/api/instance/InstancerProvider;instancer(Ldev/engine_room/flywheel/api/instance/InstanceType;Ldev/engine_room/flywheel/api/model/Model;)Ldev/engine_room/flywheel/api/instance/Instancer;"),
            require = 0, expect = 0, remap = false)
    private Model sightline$captureModel(Model model) {
        sightline$sphere = model.boundingSphere();
        if (sightline$owner != null) sightline$owner.model(null, null);
        return model;
    }

    @Inject(method = "setupStructure", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$rebuild(CallbackInfo ci) {
        if (sightline$owner != null) sightline$owner.model(structure, sightline$sphere);
    }

    @Inject(method = "<init>", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$register(VisualizationContext context, @Coerce Entity entity, float partial,
                                    CallbackInfo ci) {
        sightline$owner = FlywheelContraptions.register(embedding, context, entity, contraptionMatrix);
        if (sightline$owner != null) sightline$owner.model(structure, sightline$sphere);
    }

    @Inject(method = "_delete", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$remove(CallbackInfo ci) {
        FlywheelContraptions.remove(embedding);
        sightline$owner = null;
    }
}
