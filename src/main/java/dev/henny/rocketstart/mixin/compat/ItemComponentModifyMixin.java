package dev.henny.rocketstart.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.henny.rocketstart.compat.SingleItemPredicate;
import java.util.Iterator;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** See {@link SingleItemPredicate}: single-item modifications visit only that item instead of the whole registry. */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.item.DefaultItemComponentImpl$ModifyContextImpl", remap = false)
abstract class ItemComponentModifyMixin {
    /** Overrides the interface default {@code modify(Item, Consumer)}, which wraps the item in Predicate.isEqual. */
    public void modify(Item item, Consumer<DataComponentMap.Builder> consumer) {
        SingleItemPredicate.modify(this, item, consumer);
    }

    @WrapOperation(method = "modify", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "iterator()Ljava/util/Iterator;", remap = false))
    private Iterator<?> rocketstart$onlyNamedItem(net.minecraft.core.DefaultedRegistry<?> registry, Operation<Iterator<?>> original,
            @Local(argsOnly = true) Predicate<?> predicate) {
        return SingleItemPredicate.iterate(registry, predicate, original.call(registry));
    }
}
