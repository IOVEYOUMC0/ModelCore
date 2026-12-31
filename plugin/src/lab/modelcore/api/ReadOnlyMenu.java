package lab.modelcore.api;

import java.util.*;
import org.bukkit.inventory.Inventory;

/**
 * Optional event adapter for one player's private six-row chest. The adapter owns the
 * underlying page and the handle stays valid across successful refreshes. Paper main thread.
 */
public interface ReadOnlyMenu extends AutoCloseable {
    enum Backpack { LOCKED, LOCAL_ONLY }
    /** All top slots are read-only. Only primary clicks on buttons trigger the handler. */
    record Layout(Set<Integer> preview,Set<Integer> buttons,int close,Backpack backpack) {
        public Layout {
            preview=Set.copyOf(preview);
            buttons=Set.copyOf(buttons);
            Objects.requireNonNull(backpack);
            if(preview.isEmpty() || !buttons.contains(close) || !Collections.disjoint(preview,buttons)
                    || preview.stream().anyMatch(i->i<0 || i>=54) || buttons.stream().anyMatch(i->i<0 || i>=54))
                throw new IllegalArgumentException("Expected disjoint preview and button slots, including a close button");
        }
        public static Layout bottomRow() {
            return new Layout(range(0,45),range(45,54),53,Backpack.LOCKED);
        }
        private static Set<Integer> range(int start,int end) {
            var slots=new HashSet<Integer>();
            for(int i=start;i<end;i++) slots.add(i);
            return slots;
        }
    }
    /** Fold queued clicks into one final page. Return the same page for a button with no visual change. */
    @FunctionalInterface interface Button {
        MenuPreview.Page press(MenuPreview.Page page,int slot);
    }
    boolean isOpen();
    Inventory inventory();
    MenuPreview.Page page();
    MenuPreview.Render render();
    /** Returns false on a retired session. A refused refresh closes the old page. */
    boolean update(MenuPreview.Page page);
    /** Number of rejected excess clicks. The close button bypasses the 32-control queue. */
    long dropped();
    @Override void close();
}
