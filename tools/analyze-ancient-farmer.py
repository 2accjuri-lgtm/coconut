#!/usr/bin/env python3
"""Read a Coconut Ancient Farmer JSONL recording and print a Markdown summary."""
import argparse
from collections import Counter, defaultdict
import json
import math
import os
from pathlib import Path


DEFAULT_LOGS = Path(os.environ.get("APPDATA", str(Path.home()))) / ".minecraft" / "coconut" / "diagnostics"

ACTIVITIES = {
    "aim_wait": "Zielsuche und Ausrichten",
    "look_sync_wait": "Warten auf Blick-Update",
    "area_update_wait": "Warten auf 3×3-Blockupdates",
    "pickup_wait": "Warten auf Drops",
    "pickup_before_rtp": "Drops vor /rtp",
    "walking_to_spot": "Weg zum Finder-Kasten",
    "spot_survey_wait": "Warten auf Finder-Scan",
    "depth_recovery_wait": "Sicheren Abstieg erneut suchen",
    "walking_to_rock": "Weg zu verdecktem Gestein",
    "returning_from_branch": "Rückweg zum Hauptgang",
    "walking_to_drop": "Weg zum Drop",
    "walking_to_ore": "Weg zum Erz",
    "walking_tunnel": "Laufen im Tunnel",
    "walking_existing_tunnel": "Laufen ohne Abbau im bestehenden Gang",
    "manual_mining": "Manueller Abbau",
    "manual_moving": "Manuelle Bewegung",
    "manual_observing": "Manuelles Umschauen oder Stillstand",
    "tunnel_push_aim": "Vorwärts an der Wand beim Zielen",
    "tunnel_push_mining": "Vorwärts an der Wand beim Abbau",
    "tunnel_sweep_aim": "Tunnelwand mit kreisendem Blick absuchen",
    "tunnel_planning": "Tunnelplanung",
    "mining": "Abbauen",
    "retry_wait": "Warten nach Fehlversuch",
    "bridging": "Brücken bauen",
    "lava_escape": "Aus Lava schwimmen",
    "waiting_world": "Warten auf Welt",
    "waiting_screen": "Warten auf Menü",
    "equip_totem": "Totem ausrüsten",
    "waiting_totem": "Auf Totem-Nachschub warten",
    "digging_free": "Freigraben",
    "missing_usable_tool": "Kein brauchbares Werkzeug",
}


def find_log(path):
    if path.is_dir():
        candidates = sorted(path.glob("ancient-farmer-*.jsonl"), key=lambda file: file.stat().st_mtime)
        if not candidates:
            raise ValueError(f"Keine Ancient-Farmer-Aufnahme in {path}")
        return candidates[-1]
    return path


def percentile(values, percentile_value):
    by_size = sorted(values)
    index = max(0, math.ceil(len(by_size) * percentile_value) - 1)
    return by_size[index]


def summarize(path, comparison=None):
    events = Counter()
    activities = Counter()
    aborts = Counter()
    rejections = Counter()
    routes = defaultdict(list)
    scans = []
    phase_rows = []
    motion = Counter()
    moving_steps = []
    yaw_errors = []
    pitch_errors = []
    sent_yaw_errors = []
    longest_stall = 0
    tick_max_us = 0
    tick_total_us = 0
    total_ticks = 0
    invalid_lines = 0
    end_ms = 0
    normal_blocks = 0
    debris_blocks = 0
    area_strikes = 0
    wall_blocks = 0
    rock_per_hit = []
    harvested = 0
    start = None
    writer_end = None
    coverage_baseline = None
    coverage_latest = None
    coverage_in_spot = 0
    coverage_by_work = {}
    ore_scan_details = Counter()
    ore_decisions = Counter()
    spot_deferrals = Counter()
    spot_surveys = []
    terrain = []

    with path.open(encoding="utf-8-sig") as file:
        for line in file:
            if not line.strip():
                continue
            try:
                row = json.loads(line)
            except json.JSONDecodeError:
                invalid_lines += 1
                continue
            if not isinstance(row, dict):
                invalid_lines += 1
                continue
            event = row.get("event")
            if event == "session_start":
                start = row
                harvested = row.get("harvested_at_start", 0)
            if start is None or row.get("session") != start.get("session"):
                continue

            events[event] += 1
            end_ms = max(end_ms, row.get("t_ms", 0))
            if event == "writer_end":
                writer_end = row
            elif event == "coverage_baseline":
                coverage_baseline = row
            elif event == "sample":
                if "revealed_rock" in row:
                    coverage_latest = row["revealed_rock"]
                    coverage_in_spot = row.get("revealed_rock_in_spot", 0)
                    coverage_by_work = row.get("revealed_by_work", {})
                activities.update(row.get("activity", {}))
                total_ticks += row.get("ticks", 0)
                tick_total_us += row.get("tick_total_us", 0)
                tick_max_us = max(tick_max_us, row.get("tick_max_us", 0))
                harvested = max(harvested, row.get("harvested", 0))
            elif event == "motion":
                motion["samples"] += 1
                motion["requested"] += bool(row.get("requested_horizontal"))
                motion["collisions"] += bool(row.get("horizontal_collision"))
                motion["sprinting"] += bool(row.get("sprinting"))
                motion["discontinuities"] += bool(row.get("discontinuity"))
                if row.get("applied_horizontal"):
                    motion["applied"] += 1
                    motion["mining_while_moving"] += bool(row.get("mining_target_active")) or row.get("activity") == "manual_mining"
                    step = row.get("horizontal_step")
                    if step is not None:
                        moving_steps.append(step)
                        motion["little_progress"] += row.get("on_ground", False) and step < 0.025
                if "target_yaw_error" in row:
                    yaw_errors.append(abs(row["target_yaw_error"]))
                if "target_pitch_error" in row:
                    pitch_errors.append(abs(row["target_pitch_error"]))
                if "sent_yaw_error" in row:
                    sent_yaw_errors.append(abs(row["sent_yaw_error"]))
                longest_stall = max(longest_stall, row.get("stall_ticks", 0))
            elif event == "movement_stall":
                motion["stall_episodes"] += row.get("state") == "started"
                longest_stall = max(longest_stall, row.get("ticks", 0))
            elif event == "inventory_gain":
                harvested = max(harvested, row.get("harvested", 0))
            elif event == "route_search":
                routes[row.get("purpose", "unknown")].append(row)
            elif event == "ore_scan":
                scans.append(row["duration_us"])
                for key in ("outside_radius", "no_open_face", "avoided", "visible_or_one_cover", "direct_line_only"):
                    ore_scan_details[key] += row.get(key, 0)
            elif event == "ore_deferred":
                ore_decisions[row.get("reason", "unknown")] += 1
            elif event == "spot_deferred":
                spot_deferrals[row.get("cause", "unknown")] += 1
            elif event == "spot_survey_finished":
                spot_surveys.append(row)
            elif event == "terrain_scan":
                terrain.append(row)
            elif event == "phase_changed":
                phase_rows.append((row.get("t_ms", 0), row.get("to", "?")))
            elif event == "path_aborted":
                aborts[row.get("reason", "unknown")] += 1
            elif event == "area_rejected":
                rejections[row.get("reason", "unknown")] += 1
            elif event == "block_finished":
                if row.get("debris"):
                    debris_blocks += 1
                else:
                    normal_blocks += 1
                area_strikes += bool(row.get("area"))
                wall_blocks += bool(row.get("wall_branch"))
                if not row.get("debris") and not row.get("area") and "new_rock_from_target" in row:
                    rock_per_hit.append(row["new_rock_from_target"])

    if start is None or start.get("schema") != 1:
        raise ValueError("Keine unterstützte Ancient-Farmer-Aufnahme (Schema 1).")

    seconds = end_ms / 1000
    gain = max(0, harvested - start.get("harvested_at_start", 0))
    manual = start.get("source") == "manual"
    coverage_metric = (coverage_baseline or {}).get("coverage_metric", "legacy")
    fresh = None if coverage_baseline is None or coverage_latest is None else max(
        0, coverage_latest - coverage_baseline.get("revealed_rock", 0))
    if comparison is not None:
        comparison.update(source="manual" if manual else "farmer", seconds=seconds, harvested=gain,
                          targets=normal_blocks + debris_blocks, area_strikes=area_strikes, fresh=fresh,
                          coverage_metric=coverage_metric,
                          motion_samples=motion["samples"], moving_samples=motion["applied"],
                          mining_while_moving=motion["mining_while_moving"],
                          normal_gains=rock_per_hit, closed=bool(writer_end) and not invalid_lines
                          and not writer_end.get("lost_rows") and not writer_end.get("file_limit_reached"))
    lines = [
        "# Manuelle Ancient-Suche" if manual else "# Ancient-Farmer-Diagnose",
        "",
        f"- Aufnahme `{start.get('session', '?')}` · {seconds / 60:.1f} Min · {total_ticks:,} erfasste Ticks",
        f"- Werkzeug zu Beginn `{start.get('held_item', '?')}`" if manual else
        f"- Modus `{start.get('pickaxe_mode', '?')}` · Suchradius {start.get('search_radius', '?')} · Spot-Budget {start.get('spot_detour', '?')}",
        f"- Eingesammelt {gain} Debris · {debris_blocks} Debris-Ziele und {normal_blocks} normale Blockziele abgeschlossen · {area_strikes} 3×3-Schläge",
    ]
    if manual:
        lines.append(f"- Zugeordnete zusätzliche 3×3-Blöcke {events['area_block_finished']}")
    else:
        lines.append(f"- Finder-Kästen betreten {events['spot_entered']} · /rtp gesendet {events['rtp_sent']} · Todesbildschirme {events['death_screen']}")
    if seconds >= 60:
        lines.append(f"- Hochgerechneter Durchsatz {gain * 3600 / seconds:.1f} Debris pro Stunde über die gesamte Aufnahme")
    if total_ticks:
        label = "Aufnahme-Tick" if manual else "Farmer-Tick"
        lines.append(f"- {label} im Schnitt {tick_total_us / total_ticks / 1000:.2f} ms · Maximum {tick_max_us / 1000:.2f} ms")

    if fresh is not None:
        in_boxes = max(0, coverage_in_spot - coverage_baseline.get("revealed_rock_in_spot", 0))
        rate = f" · {fresh * 60 / seconds:.0f} Blöcke/Min" if seconds > 0 else ""
        box_text = "" if manual else f" · in Finder-Kästen {in_boxes:,}"
        label = "Erstmals sichtbar gewordenes Gestein" if coverage_metric != "legacy" else "Erfasstes Gestein (alte Messung)"
        lines.insert(3, f"- {label} {fresh:,} Blöcke{box_text}{rate}")
    if events["rock_access"]:
        lines.append(f"- Sichere Zugänge zu verdecktem Gestein {events['rock_access']:,}")
    if events["access_cut_started"] or events["access_cut_invalidated"]:
        lines.append(f"- Nach Anmarsch begonnene Abbauabschnitte {events['access_cut_started']:,}"
                     f" · verworfene Zugänge {events['access_cut_invalidated']:,}")
    if events["spot_approach_selected"]:
        lines.append(f"- Ausgewählte Finder-Zugänge {events['spot_approach_selected']:,} · erreichte Kästen {events['spot_entered']:,}")
    if events["spot_passage_found"] or events["spot_cluster_local_cut"]:
        lines.append(f"- Längere Zugänge über alte Gänge {events['spot_passage_found']:,}"
                     f" · neue Abbauabschnitte im Kasten-Umkreis {events['spot_cluster_local_cut']:,}")
    if events["height_shaft"] or events["height_recovery_exhausted"]:
        lines.append(f"- Senkrechte Abbauschritte {events['height_shaft']:,}"
                     f" · nach erneuter Suche aufgegebene Abstiege {events['height_recovery_exhausted']:,}")
    if spot_surveys:
        accepted = sum(row.get("accepted", False) for row in spot_surveys)
        last = spot_surveys[-1]
        lines.append(f"- Finder-Gegenden angenommen {accepted} · zu wenige Kästen {len(spot_surveys) - accepted}"
                     f" · zuletzt {last['nearby_boxes']} von {last['required_boxes']} Kästen")
    for reason, count in spot_deferrals.most_common():
        lines.append(f"- Finder-Kasten zurückgestellt `{reason}` · {count:,}")
    if coverage_by_work:
        before = (coverage_baseline or {}).get("revealed_by_work", {})
        labels = {"MAIN": "Hauptgang", "SIDE": "Seitenstollen", "ACCESS": "Zugang",
                  "SPOT_ACCESS": "Anmarsch zum Finder-Kasten", "HEIGHT": "Höhenwechsel", "ORE": "Erzabbau"}
        counts = {labels.get(key, key): max(0, last - before.get(key, 0)) for key, last in coverage_by_work.items()}
        text = " · ".join(f"{label} {count:,}" for label, count in counts.items() if count)
        if text:
            lines.append(f"- Neue Sicht nach Aufgabe · {text}")
    if events["lava_stalled"] or events["lava_retry"]:
        lines.append(f"- Lava-Flucht · {events['lava_retry']} neue Versuche · {events['lava_stalled']} Abbrüche ohne Fortschritt")
    if events["wall_branch"]:
        lines.append(f"- Geplante Wandabzweige {events['wall_branch']:,} · dort abgeschlossene Blockziele {wall_blocks:,}")
    if events["wall_branch_completed"] or events["wall_branch_entrance_hit"]:
        lines.append(f"- Rückkehr zum Hauptgang {events['wall_branch_completed']:,} · Abgebaute Blöcke vom Eingang des Seitenstollens aus {events['wall_branch_entrance_hit']:,}")
    if events["coverage_route"] or events["tunnel_ahead_hit"]:
        lines.append(f"- Auf neue Sichtfläche geplante Wege {events['coverage_route'] + events['wall_branch']:,}"
                     f" · Treffer in der übernächsten Tunnelspalte {events['tunnel_ahead_hit']:,}")
    if events["tunnel_frontage"]:
        lines.append(f"- Zusätzliche Abbauziele im Vorwärtslauf {events['tunnel_frontage']:,}")
    if activities["tunnel_sweep_aim"] or events["tunnel_sweep_side"]:
        lines.append(f"- Kreisender Blick {activities['tunnel_sweep_aim']:,} Ticks · gewählte Seitenziele {events['tunnel_sweep_side']:,}")
    if rock_per_hit:
        zero = rock_per_hit.count(0)
        lines.append(f"- Neu aufgedecktes Gestein pro normalem Abbauziel: Ø {sum(rock_per_hit) / len(rock_per_hit):.2f}"
                     f" · {zero:,} von {len(rock_per_hit):,} ohne neue Scanfläche ({100 * zero / len(rock_per_hit):.1f} %)")

    if activities:
        lines += ["", "## Wo die Ticks geblieben sind", ""]
        for name, count in activities.most_common():
            label = ACTIVITIES.get(name, name)
            lines.append(f"- {label} · {count:,} Ticks · {100 * count / total_ticks:.1f} %")

    if motion["samples"]:
        lines += ["", "## Bewegung und Blick", "",
                  f"- {motion['samples']:,} Stichproben · horizontale Eingabe angefordert {motion['requested']:,} "
                  f"· angewendet {motion['applied']:,} · Sprint {motion['sprinting']:,}",
                  f"- Am Boden mit Eingabe und kaum Fortschritt {motion['little_progress']:,} Stichproben · seitliche Kollisionen {motion['collisions']:,}",
                  f"- Festhänger {motion['stall_episodes']} · längster {longest_stall} Ticks · Sprünge in der Positionsfolge {motion['discontinuities']}"]
        if moving_steps:
            lines.append(f"- Horizontale Strecke bei Bewegungseingabe p50 {percentile(moving_steps, .50):.3f} Blöcke/Tick "
                         f"· p95 {percentile(moving_steps, .95):.3f} Blöcke/Tick")
        for label, errors in (("Yaw zum Sollblick", yaw_errors), ("Pitch zum Sollblick", pitch_errors),
                              ("Yaw zum zuletzt gesendeten Blick", sent_yaw_errors)):
            if errors:
                lines.append(f"- {label} · p50 {percentile(errors, .50):.1f}° · p95 {percentile(errors, .95):.1f}°")

    if routes:
        lines += ["", "## Wegsuche", "", "| Ziel | Aufrufe | Wege gefunden | Kein Weg | Knotenlimit | p50 ms | p95 ms |",
                  "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
        for purpose, entries in sorted(routes.items()):
            durations = [row["duration_us"] for row in entries]
            counts = Counter(row.get("result") for row in entries)
            lines.append(f"| {purpose} | {len(entries)} | {counts['found'] + counts['already_there'] + counts['direct']} | {counts['no_path']} | "
                         f"{counts['node_limit']} | {percentile(durations, .50) / 1000:.2f} | {percentile(durations, .95) / 1000:.2f} |")
    if scans:
        lines += ["", f"Erz-Scans {len(scans)} · p50 {percentile(scans, .50) / 1000:.2f} ms · p95 {percentile(scans, .95) / 1000:.2f} ms"]
        if terrain:
            lines.append(f"- Beobachtungen je Scan aufsummiert · außerhalb des Radius {ore_scan_details['outside_radius']:,}"
                         f" · keine offene Blockseite und kein Trefferstrahl {ore_scan_details['no_open_face']:,}"
                         f" · gemieden {ore_scan_details['avoided']:,} · als Kandidaten erfasst "
                         f"{ore_scan_details['visible_or_one_cover'] + ore_scan_details['direct_line_only']:,}")
        if events['ore_in_reach'] or events['ore_route_selected'] or events['ore_cover_target']:
            lines.append(f"- Direkte Erz-Ziele {events['ore_in_reach']:,} · Anmarsch {events['ore_route_selected']:,}"
                         f" · ein Deckblock {events['ore_cover_target']:,} · Einsammeln bestätigt {events['ore_pickup_confirmed']:,}"
                         f" · Einsammelzeit abgelaufen {events['ore_pickup_timeout']:,}")
        for reason, count in ore_decisions.most_common():
            lines.append(f"- Erz zurückgestellt `{reason}` · {count:,}")
    if terrain:
        def median(name):
            return percentile([row.get(name, 0) for row in terrain], .50)

        lines += ["", "## Umgebung", "",
                  f"- {len(terrain):,} Stichproben · Median je 125 Probenblöcken"
                  f" {median('open')} offen, {median('rock')} abbaubares Gestein, {median('lava')} Lava."
                  f" · Median sichere Standfelder {median('safe_stands')}, davon auf Y14–16 {median('safe_in_band')}",
                  f"- Lava in {sum(row.get('lava', 0) > 0 for row in terrain):,} Stichproben"
                  f" · keine sicheren Standfelder im Höhenband in {sum(row.get('safe_in_band', 0) == 0 for row in terrain):,} Stichproben"]

    lines += ["", "## Abbrüche und Auffälligkeiten", "",
              f"- Pfade abgebrochen {events['path_aborted']} · Neuplanungen bei Stillstand {events['unstuck']} · Block-Timeouts {events['block_timeout']}",
              f"- Wiederholte Blockversuche {events['block_retry']} · Werkzeugwechsel {events['tool_changed']} · Java-Fehler {events['exception']}"]
    for reason, count in aborts.most_common():
        lines.append(f"- Pfadabbruch `{reason}` · {count}")
    for reason, count in rejections.most_common():
        lines.append(f"- 3×3 verworfen `{reason}` · {count}")
    if phase_rows:
        lines += ["", "Letzte Phasenwechsel", ""]
        lines.extend(f"- {elapsed / 1000:.1f} s · {phase}" for elapsed, phase in phase_rows[-10:])
    if invalid_lines or not writer_end or writer_end.get("lost_rows") or writer_end.get("file_limit_reached"):
        lines += ["", "## Vollständigkeit", "",
                  f"- Unlesbare Zeilen {invalid_lines} · Aufnahme abgeschlossen {'ja' if writer_end else 'nein'}"]
        if writer_end:
            lines.append(f"- Verlorene Einträge {writer_end.get('lost_rows', 0)} · Dateilimit erreicht "
                         f"{'ja' if writer_end.get('file_limit_reached') else 'nein'}")
    return "\n".join(lines) + "\n"


def compare(first, second):
    measures = {}
    for path in (first, second):
        run = {}
        summarize(path, run)
        measures[run["source"]] = run
    if len(measures) != 2:
        raise ValueError("Für den Vergleich eine manuelle Aufnahme und einen Farmer-Lauf auswählen.")

    def rate(run, key):
        value = run[key]
        return f"{value * 60 / run['seconds']:.1f}" if value is not None and run["seconds"] > 0 else "–"

    def per_target(run, zero=False):
        values = run["normal_gains"]
        if not values:
            return "–"
        if zero:
            return f"{values.count(0) / len(values):.1%} ({values.count(0)}/{len(values)})"
        return f"{sum(values) / len(values):.2f}"

    manual, farmer = measures["manual"], measures["farmer"]
    mixed_metrics = manual["coverage_metric"] != farmer["coverage_metric"]
    rows = [
        ("Aufnahmedauer (min)", lambda run: f"{run['seconds'] / 60:.2f}"),
        ("Erstmals sichtbar gewordenes Gestein gesamt", lambda run: "–" if mixed_metrics or run["fresh"] is None else str(run["fresh"])),
        ("Erstmals sichtbar gewordenes Gestein pro Minute", lambda run: "–" if mixed_metrics else rate(run, "fresh")),
        ("Abgeschlossene Hauptziele pro Minute", lambda run: rate(run, "targets")),
        ("3×3-Schläge", lambda run: str(run["area_strikes"])),
        ("Bewegung in den Stichproben", lambda run: f"{run['moving_samples'] / run['motion_samples']:.1%}"
         if run["motion_samples"] else "–"),
        ("Abbauziel während Bewegung", lambda run: f"{run['mining_while_moving'] / run['moving_samples']:.1%}"
         if run["moving_samples"] else "–"),
        ("Neues Gestein pro normalem Abbauziel", per_target),
        ("Normale Ziele ohne neue Scanfläche", lambda run: per_target(run, zero=True)),
        ("Eingesammeltes Ancient Debris", lambda run: str(run["harvested"])),
    ]
    lines = ["# Manuelle Suche und Ancient Farmer", "", "| Messwert | Manuell | Farmer |", "| --- | ---: | ---: |"]
    lines.extend(f"| {label} | {value(manual)} | {value(farmer)} |" for label, value in rows)
    lines.extend(["", "Die Raten beziehen sich auf die ganze Aufnahme. Die Werte pro Abbauziel berücksichtigen nur Einzelabbau ohne 3×3 und ohne Ancient Debris."])
    if mixed_metrics:
        lines.append("Die Aufnahmen verwenden unterschiedliche Sichtmessungen. Die Scanfläche ist erst mit zwei Aufnahmen derselben Messung vergleichbar.")
    elif manual["coverage_metric"] == "legacy":
        lines.append("Die alte Sichtmessung zählt auch beim Betreten bestehender Gänge. Die obigen Gesteinswerte sind Schätzungen.")
    if not manual["closed"] or not farmer["closed"]:
        lines.append("Mindestens eine Aufnahme läuft noch oder enthält fehlende Einträge.")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", nargs="?", type=Path, default=DEFAULT_LOGS,
                        help="JSONL-Datei oder Ordner. Aus einem Ordner wird die neueste Aufnahme gelesen.")
    parser.add_argument("-o", "--output", type=Path, help="Bericht als Markdown speichern.")
    parser.add_argument("--compare", type=Path, metavar="JSONL",
                        help="Zweite Aufnahme für einen Vergleich zwischen manueller Suche und Farmer.")
    args = parser.parse_args()
    try:
        log_file = find_log(args.path)
        result = compare(log_file, find_log(args.compare)) if args.compare else summarize(log_file)
        if args.output:
            args.output.write_text(result, encoding="utf-8")
        else:
            print(result, end="")
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"Auswertung fehlgeschlagen: {error}\n")


if __name__ == "__main__":
    main()
