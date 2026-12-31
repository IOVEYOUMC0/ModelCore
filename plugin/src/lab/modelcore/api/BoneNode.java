package lab.modelcore.api;

/**
 * An exported Native control, read-only ancestor or locator. Use key for an unambiguous lookup.
 * Parent is a node index in the same immutable list, or -1 for roots.
 */
public record BoneNode(String key,String id,String name,int parent,boolean writable,boolean locator) {}
