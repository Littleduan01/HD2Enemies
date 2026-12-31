package com.myhd2.hd2enemies.mixin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import software.bernie.geckolib.loading.json.raw.PolyMesh;
import software.bernie.geckolib.loading.json.raw.PolysUnion;
import software.bernie.geckolib.loading.json.typeadapter.KeyFramesAdapter;

/**
 * GeckoLib 4.9.2 registers every model deserializer in
 * {@code KeyFramesAdapter.<clinit>} - except {@link PolyMesh} and
 * {@link PolysUnion}.
 * <p>
 * Without those two, {@code Bone.deserializer()}'s call to
 * {@code ctx.deserialize(element, PolyMesh.class)} falls back to plain Gson
 * reflection, which cannot handle a poly_mesh block at all. The result is the
 * well-known cascade:
 * <pre>
 *   array form -&gt; Expected BEGIN_OBJECT but was BEGIN_ARRAY
 *   object form -&gt; silently builds an empty record (union == null)
 * </pre>
 * and later, if a mesh does get through, {@code PolyMeshConverter.convertToCube}
 * throws {@code Index 2 out of bounds for length 1}.
 * <p>
 * We only ADD the two missing registrations - no GeckoLib behaviour is replaced.
 * The injection point is the {@code GsonBuilder.create()} call inside
 * {@code <clinit>}, i.e. the last moment where the builder is still mutable.
 * <p>
 * GeckoMesh 1.1 tries to solve the same problem but targets
 * {@code JsonUtil.<clinit>}, a class that has no static initialiser in 4.9.2 -
 * which is why its mixin fails to apply.
 */
@Mixin(value = KeyFramesAdapter.class, remap = false)
public class GeckoGsonMixin {

    @Redirect(
            method = "<clinit>",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/gson/GsonBuilder;create()Lcom/google/gson/Gson;",
                    remap = false
            ),
            remap = false
    )
    private static Gson hd2enemies$registerPolyMeshAdapters(GsonBuilder builder) {
        builder.registerTypeAdapter(PolyMesh.class, PolyMesh.deserializer());
        builder.registerTypeAdapter(PolysUnion.class, PolysUnion.deserializer());
        return builder.create();
    }
}
