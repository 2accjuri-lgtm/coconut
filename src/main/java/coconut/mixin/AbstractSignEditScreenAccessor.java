package coconut.mixin;

import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Die Zeilen eines Schilds im Bearbeiten-Bildschirm - dort schreiben Server ihre Eingabe-Hinweise hin. */
@Mixin(AbstractSignEditScreen.class)
public interface AbstractSignEditScreenAccessor {
    @Accessor("messages")
    String[] coconut$getMessages();
}
