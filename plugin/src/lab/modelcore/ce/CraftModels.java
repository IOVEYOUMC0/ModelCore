package lab.modelcore.ce;

import lab.modelcore.FurnitureRuntime.*;
import lab.modelcore.api.BoneOverride;
import lab.modelcore.api.DisplayAnimation;
import net.momirealms.craftengine.core.entity.Entity;
import net.momirealms.craftengine.core.entity.furniture.ExternalModel;
import net.momirealms.craftengine.core.entity.furniture.Furniture;
import net.momirealms.craftengine.core.entity.furniture.FurnitureVariant;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.plugin.compatibility.CompatibilityManager;
import net.momirealms.craftengine.core.plugin.compatibility.ModelProvider;

/** Explicit prefix only. Never consumes another plugin's unqualified model ID. */
final class CraftModels implements ModelProvider {
    private static final String PREFIX="modelcore/";
    private final CraftFurniture bridge;
    CraftModels(CraftFurniture bridge) { this.bridge=bridge; }
    static void register(CraftFurniture bridge,CompatibilityManager manager) {
        if(manager.getModelProvider(CraftFurniture.PLUGIN)!=null)
            throw new IllegalStateException("ModelCore provider key is occupied");
        manager.registerModelProvider(new CraftModels(bridge));
    }
    @Override public String plugin() { return CraftFurniture.PLUGIN; }
    @Override public int remapEntityId(int id) { return id; }
    @Override public ExternalModel createModel(String name) {
        if(!bridge.open() || name==null || !name.startsWith(PREFIX)) return null;
        String id=name.substring(PREFIX.length());
        return id.matches("[a-zA-Z0-9_.-]+")?new Blueprint(bridge,id):null;
    }
    private record Blueprint(CraftFurniture bridge,String id) implements ExternalModel {
        @Override public String plugin() { return CraftFurniture.PLUGIN; }
        @Override public void bindModel(Entity entity) {
            if(bridge.open()) bridge.submit(new Binding(this,entity));
        }
    }
    private static final class Binding implements Target {
        final Blueprint model;
        final Entity entity;
        final Spec spec;
        Furniture furniture;
        FurnitureVariant variant;
        Binding(Blueprint model,Entity entity) {
            this.model=model;
            this.entity=entity;
            spec=new Spec("blueprint",model.id,"",DisplayAnimation.Speed.NORMAL,1,
                new BoneOverride.Rotation(0,0,0,1),PREFIX+model.id,true);
        }
        public Object key() { return entity; }
        public Spec spec() { return spec; }
        public boolean active() { return model.bridge.open(); }
        public long generation() { return 0; }
        public Anchor resolve() {
            if(!(entity.platformEntity() instanceof org.bukkit.entity.Entity host) || !host.isValid()) return null;
            var owner=CraftEngine.instance().furnitureManager().loadedFurnitureByMetaEntityId(host.getEntityId());
            if(owner==null || owner.metaDataEntity().platformEntity()!=host || !owner.isValid()) return null;
            var selected=owner.currentVariant();
            if(selected==null || selected.externalModel()==null) return null;
            if(furniture==null) {
                // Creation precedes registration. Check the current supplier once, only
                // after the manager knows this exact entity, then compare identities.
                if(!model.equals(selected.externalModel().get())) return null;
                furniture=owner; variant=selected;
            }
            if(furniture!=owner || variant!=selected) return null;
            return new Anchor(host,variant,host.getLocation());
        }
    }
}
