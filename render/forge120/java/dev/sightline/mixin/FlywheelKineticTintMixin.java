package dev.sightline.mixin;

import com.simibubi.create.content.kinetics.base.RotatingInstance;
import com.simibubi.create.content.kinetics.base.SingleAxisRotatingVisual;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.sightline.FlywheelKinetics;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Create 6.0.8's tick only rewrites the overstress tint. Compare the current
 * values around that write, not against the previous tick. A speed, light,
 * origin or membership change may already have dirtied the same row.
 */
@Pseudo
@Mixin(targets="com.simibubi.create.content.kinetics.base.SingleAxisRotatingVisual",remap=false)
abstract class FlywheelKineticTintMixin implements FlywheelKinetics.Rotor {
    @Shadow @Final protected RotatingInstance rotatingModel;
    @Unique private int sightline$beforeTint;
    @Unique private boolean sightline$compareTint;

    @Override public Instance sightline$singleRotor() {
        return ((Object)this).getClass()==SingleAxisRotatingVisual.class ? rotatingModel : null;
    }

    @Inject(method="tick(Ldev/engine_room/flywheel/api/visual/TickableVisual$Context;)V",
            at=@At("HEAD"),require=0,expect=0,remap=false)
    private void sightline$beforeTint(CallbackInfo ci) {
        sightline$compareTint=FlywheelKinetics.active() && ((Object)this).getClass()==SingleAxisRotatingVisual.class
                && rotatingModel!=null && rotatingModel.getClass()==RotatingInstance.class;
        if (sightline$compareTint) sightline$beforeTint=FlywheelKinetics.rgba(rotatingModel);
    }

    @Redirect(method="tick(Ldev/engine_room/flywheel/api/visual/TickableVisual$Context;)V",
            at=@At(value="INVOKE",target="Lcom/simibubi/create/content/kinetics/base/RotatingInstance;setChanged()V"),
            require=0,expect=0,remap=false)
    private void sightline$notifyTint(RotatingInstance instance) {
        boolean compare=sightline$compareTint;
        sightline$compareTint=false;
        if (compare && instance==rotatingModel && FlywheelKinetics.unchanged(sightline$beforeTint,instance)) return;
        instance.setChanged();
    }
}
