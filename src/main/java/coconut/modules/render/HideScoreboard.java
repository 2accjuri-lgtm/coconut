package coconut.modules.render;

import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.event.EventHandler;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardDisplaySlot;
import net.minecraft.scoreboard.ScoreboardObjective;

public class HideScoreboard extends Module {
    private ScoreboardObjective savedObjective = null;

    public HideScoreboard() {
        super(Categories.Render, "hide-scoreboard", "Blendet das Scoreboard am Rand aus.");
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (this.mc.world != null) {
            Scoreboard scoreboard = this.mc.world.getScoreboard();
            ScoreboardObjective current = scoreboard.getObjectiveForSlot(ScoreboardDisplaySlot.SIDEBAR);
            if (current != null) {
                if (this.savedObjective == null) {
                    this.savedObjective = current;
                }

                scoreboard.setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, null);
            }
        }
    }

    @Override
    public void onDeactivate() {
        if (this.mc.world != null && this.savedObjective != null) {
            this.mc.world.getScoreboard().setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, this.savedObjective);
            this.savedObjective = null;
        }
    }
}
