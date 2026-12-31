package lab.modelcore;

import java.util.List;
import lab.modelcore.api.ModelImage;
import lab.modelcore.api.ModelInfo;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.object.SpriteObjectContents;

/** Verifies the static text-image contract without a running server or CraftEngine instance. */
public final class ModelImageTest {
    private static int checks;

    public static void main(String[] args) {
        ModelInfo model = new ModelInfo("brass_skiff", "晴空邮艇", "modelcore:brass_skiff", List.of("idle"), 2.0);
        ModelImage image = new ModelImage(model);
        check(image.sprite().asString().equals("modelcore:item/brass_skiff"), "sprite id");
        check(image.imageId().asString().equals("modelcore:item/brass_skiff"), "image id");
        check(image.file().equals("modelcore:item/brass_skiff.png"), "CE file");
        check(image.placeholder().equals("<image:modelcore:item/brass_skiff>"), "CE placeholder");
        check(image.miniMessage().equals(image.placeholder()), "placeholder alias");
        check(image.component() instanceof ObjectComponent, "component is an object");
        check(((ObjectComponent) image.component()).contents() instanceof SpriteObjectContents, "component is sprite");
        check(((SpriteObjectContents) ((ObjectComponent) image.component()).contents()).sprite()
            .equals(image.sprite()), "component sprite id");
        check(image.craftEngineDefinition().equals(
            "images:\n  modelcore:item/brass_skiff:\n    file: modelcore:item/brass_skiff.png\n    font: modelcore:images\n"),
            "CE definition");
        try {
            new ModelImage(new ModelInfo("Bad ID", "bad", "modelcore:bad", List.of(), 1));
            check(false, "invalid model id accepted");
        } catch (IllegalArgumentException expected) {
            ++checks;
        }
        var nested = new ModelImage(new ModelInfo("Pet", "Pet", "pets:animals/cat", List.of(), 1));
        check(nested.placeholder().equals("<image:pets:item/animals/cat>"), "CE uses the sprite path, not the alias");
        for (String invalid : List.of("pets:Cat", "pets:../cat", "pets:animals//cat", "pets:cat>","pets:cat\nother: value")) {
            try {
                new ModelImage(new ModelInfo("pet", "Pet", invalid, List.of(), 1));
                check(false, "invalid item model accepted");
            } catch (IllegalArgumentException expected) {
                ++checks;
            }
        }
        System.out.println("Model image: " + checks + " checks");
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        ++checks;
    }
}
