package coconut.modules.render;

import coconut.event.events.world.TickEvent;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.module.Categories;
import coconut.module.Module;
import java.util.ArrayList;
import java.util.List;
import coconut.event.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.scoreboard.ScoreAccess;
import net.minecraft.scoreboard.ScoreHolder;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardCriterion;
import net.minecraft.scoreboard.ScoreboardDisplaySlot;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.minecraft.scoreboard.Team;
import net.minecraft.scoreboard.ScoreboardCriterion.RenderType;
import net.minecraft.scoreboard.number.BlankNumberFormat;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;

public class FakeScoreboard extends Module {
    private static final String SCOREBOARD_NAME = "glazed_custom";
    private ScoreboardObjective customObjective;
    private ScoreboardObjective originalObjective;
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final List<String> teamNames = new ArrayList<>();
    private long keyallStartTime = 0L;
    private long keyallInitialTime = 0L;
    private long lastMsUpdate = 0L;
    private int displayMs = 0;
    private int msChangeDirection = 1;
    private long lastScoreboardUpdate = 0L;
    private final SettingGroup sgStats = this.settings.getDefaultGroup();
    private final Setting<String> title = this.sgStats
        .add(new StringSetting.Builder().name("title").defaultValue("Glazed on top").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> money = this.sgStats
        .add(new StringSetting.Builder().name("money").defaultValue("67").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> shards = this.sgStats
        .add(new StringSetting.Builder().name("shards").defaultValue("67").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> kills = this.sgStats
        .add(new StringSetting.Builder().name("kills").defaultValue("67").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> deaths = this.sgStats
        .add(new StringSetting.Builder().name("deaths").defaultValue("67").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> keyall = this.sgStats
        .add(new StringSetting.Builder().name("keyall").defaultValue("67").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> playtime = this.sgStats
        .add(new StringSetting.Builder().name("playtime").defaultValue("6h 7m").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> team = this.sgStats
        .add(new StringSetting.Builder().name("team").defaultValue("Glazed on top").onChanged(s -> this.safeUpdate()).build());
    private final Setting<String> footer = this.sgStats
        .add(new StringSetting.Builder().name("footer").defaultValue(" Glazed(67ms)").onChanged(s -> this.safeUpdate()).build());

    public FakeScoreboard() {
        super(Categories.Render, "fake-scoreboard", "Custom scoreboard overlay for Glazed.");
    }

    private void safeUpdate() {
        if (this.isActive() && this.mc.world != null && this.mc.player != null) {
            this.updateScoreboard();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (this.isActive() && this.mc.world != null && this.mc.player != null) {
            long currentTime = System.currentTimeMillis();
            if (currentTime - this.lastScoreboardUpdate >= 1000L) {
                this.updateScoreboard();
                this.lastScoreboardUpdate = currentTime;
            }
        }
    }

    @Override
    public void onActivate() {
        if (this.mc.world != null && this.mc.player != null) {
            Scoreboard scoreboard = this.mc.world.getScoreboard();
            this.originalObjective = scoreboard.getObjectiveForSlot(ScoreboardDisplaySlot.SIDEBAR);
            this.keyallStartTime = System.currentTimeMillis();
            this.keyallInitialTime = 3599L;
            this.lastMsUpdate = System.currentTimeMillis();
            this.displayMs = 50 + (int)(Math.random() * 50.0);
            this.msChangeDirection = Math.random() < 0.5 ? 1 : -1;
            this.updateScoreboard();
        }
    }

    @Override
    public void onDeactivate() {
        if (this.mc.world != null) {
            try {
                Scoreboard scoreboard = this.mc.world.getScoreboard();
                this.cleanupTeams(scoreboard);
                if (this.customObjective != null) {
                    try {
                        scoreboard.removeObjective(this.customObjective);
                    } catch (Exception var4) {
                    }

                    this.customObjective = null;
                }

                if (this.originalObjective != null) {
                    try {
                        scoreboard.setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, this.originalObjective);
                    } catch (Exception e) {
                        scoreboard.setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, null);
                    }
                } else {
                    scoreboard.setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, null);
                }

                this.originalObjective = null;
            } catch (Exception var5) {
            }
        }
    }

    private void cleanupTeams(Scoreboard scoreboard) {
        for (String teamName : this.teamNames) {
            try {
                Team team = scoreboard.getTeam(teamName);
                if (team != null) {
                    scoreboard.removeTeam(team);
                }
            } catch (Exception var5) {
            }
        }

        this.teamNames.clear();
    }

    public void updateScoreboard() {
        if (this.mc.world != null && this.mc.player != null) {
            Scoreboard scoreboard = this.mc.world.getScoreboard();
            this.cleanupTeams(scoreboard);
            if (this.customObjective != null) {
                scoreboard.removeObjective(this.customObjective);
            }

            this.customObjective = scoreboard.addObjective(
                "glazed_custom", ScoreboardCriterion.DUMMY, this.gradientTitle(this.title.get()), RenderType.INTEGER, false, BlankNumberFormat.INSTANCE
            );
            scoreboard.setObjectiveSlot(ScoreboardDisplaySlot.SIDEBAR, this.customObjective);
            List<MutableText> entries = this.generateEntriesText();

            for (int i = 0; i < entries.size(); i++) {
                String teamName = "glazed_team_" + i;
                this.teamNames.add(teamName);
                Team t = scoreboard.getTeam(teamName);
                if (t != null) {
                    scoreboard.removeTeam(t);
                }

                t = scoreboard.addTeam(teamName);
                t.setPrefix(entries.get(i));
                String holderName = "\u00a7" + Integer.toHexString(i);
                ScoreHolder holder = ScoreHolder.fromName(holderName);
                scoreboard.removeScore(holder, this.customObjective);
                ScoreAccess score = scoreboard.getOrCreateScore(holder, this.customObjective);
                score.setScore(entries.size() - i);
                scoreboard.addScoreHolderToTeam(holderName, t);
            }
        }
    }

    private int getRealPing() {
        if (this.mc.player != null && this.mc.getNetworkHandler() != null) {
            PlayerListEntry entry = this.mc.getNetworkHandler().getPlayerListEntry(this.mc.player.getUuid());
            return entry != null ? entry.getLatency() : 0;
        } else {
            return 0;
        }
    }

    private String getKeyallTimer() {
        long elapsed = System.currentTimeMillis() - this.keyallStartTime;
        long elapsedSeconds = elapsed / 1000L;
        long remainingSeconds = Math.max(0L, this.keyallInitialTime - elapsedSeconds);
        long minutes = remainingSeconds / 60L;
        long seconds = remainingSeconds % 60L;
        return String.format("%dm %ds", minutes, seconds);
    }

    private String getFooterWithMs() {
        long currentTime = System.currentTimeMillis();
        if (currentTime - this.lastMsUpdate > 2000L + (long)(Math.random() * 2000.0)) {
            int change = 1 + (int)(Math.random() * 5.0);
            this.displayMs = this.displayMs + this.msChangeDirection * change;
            if (this.displayMs < 20) {
                this.displayMs = 20;
                this.msChangeDirection = 1;
            } else if (this.displayMs > 150) {
                this.displayMs = 150;
                this.msChangeDirection = -1;
            }

            if (Math.random() < 0.1) {
                this.msChangeDirection *= -1;
            }

            this.lastMsUpdate = currentTime;
        }

        String raw = this.footer.get();
        int start = raw.indexOf(40);
        int end = raw.indexOf(41);
        if (start != -1 && end != -1 && end > start) {
            String region = raw.substring(0, start).trim();
            return region + "(" + this.displayMs + "ms)";
        } else {
            return raw;
        }
    }

    private List<MutableText> generateEntriesText() {
        return List.of(
            this.text(" "),
            this.colored("$ ", 65280).append(this.colored("Money: ", 16777215)).append(this.colored(this.money.get(), 65280)),
            this.colored("\u2605 ", 10814460).append(this.colored("Shards: ", 16777215)).append(this.colored(this.shards.get(), 10814460)),
            this.colored("\ud83d\udde1 ", 16711680).append(this.colored("Kills: ", 16777215)).append(this.colored(this.kills.get(), 16711680)),
            this.colored("\u2620 ", 16545539).append(this.colored("Deaths: ", 16777215)).append(this.colored(this.deaths.get(), 16545539)),
            this.colored("\u231b ", 41727).append(this.colored("Keyall: ", 16777215)).append(this.colored(this.getKeyallTimer(), 41727)),
            this.colored("\u231a ", 16770560).append(this.colored("Playtime: ", 16777215)).append(this.colored(this.playtime.get(), 16770560)),
            this.colored("\ud83e\ude93 ", 41727).append(this.colored("Team: ", 16777215)).append(this.colored(this.team.get(), 41727)),
            this.text(" "),
            this.footerText()
        );
    }

    private MutableText footerText() {
        String raw = this.getFooterWithMs();
        int start = raw.indexOf(40);
        int end = raw.indexOf(41);
        if (start != -1 && end != -1 && end > start) {
            String region = raw.substring(0, start).trim();
            String pingValue = raw.substring(start + 1, end).trim();
            return this.colored(region + " ", 10526880)
                .append(this.colored("(", 10526880))
                .append(this.colored(pingValue, 41727))
                .append(this.colored(")", 10526880));
        } else {
            return this.colored(raw, 10526880);
        }
    }

    private MutableText colored(String text, int rgb) {
        return Text.literal(text).setStyle(Style.EMPTY.withColor(TextColor.fromRgb(rgb)));
    }

    private MutableText text(String s) {
        return Text.literal(s);
    }

    private MutableText gradientTitle(String text) {
        return this.gradient(text, 31993, 50937);
    }

    private MutableText gradient(String text, int startColor, int endColor) {
        int startR = startColor >> 16 & 0xFF;
        int startG = startColor >> 8 & 0xFF;
        int startB = startColor & 0xFF;
        int endR = endColor >> 16 & 0xFF;
        int endG = endColor >> 8 & 0xFF;
        int endB = endColor & 0xFF;
        MutableText result = Text.empty();
        int len = Math.max(1, text.length());

        for (int i = 0; i < len; i++) {
            float t = (float)i / Math.max(len - 1, 1);
            int r = Math.round(startR + (endR - startR) * t);
            int g = Math.round(startG + (endG - startG) * t);
            int b = Math.round(startB + (endB - startB) * t);
            result.append(Text.literal(String.valueOf(text.charAt(i))).setStyle(Style.EMPTY.withColor(TextColor.fromRgb(r << 16 | g << 8 | b))));
        }

        return result;
    }
}
