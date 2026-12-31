package example;

import java.util.*;
import lab.modelcore.api.BlockStructure;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.property.Property;
import org.bukkit.block.Block;

/** Optional CE consumer. Load this adapter only while CraftEngine is enabled.
 * Call on the block's owning thread, after checking the chunk is loaded. */
public final class CraftEngineCells {
    private CraftEngineCells() {}

    public static Optional<BlockStructure.State> read(Block block) {
        var state=CraftEngineBlocks.getCustomBlockState(block);
        if(state==null) return Optional.empty();
        var properties=new TreeMap<String,String>();
        for(var key:state.getProperties()) properties.put(key.name(),value(state,key));
        return Optional.of(new BlockStructure.State(state.owner().value().id().toString(),properties));
    }
    private static <T extends Comparable<T>> String value(ImmutableBlockState state,Property<T> key) {
        return key.valueName(state.get(key));
    }
}
