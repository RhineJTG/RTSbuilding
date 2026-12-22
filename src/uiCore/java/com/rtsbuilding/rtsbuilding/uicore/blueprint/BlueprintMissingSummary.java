package com.rtsbuilding.rtsbuilding.uicore.blueprint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 蓝图放置窗的缺口统计快照：只保留真正缺少的条目，缺得最多的排在最前。 */
public final class BlueprintMissingSummary {
    public static final BlueprintMissingSummary EMPTY =
            new BlueprintMissingSummary(Collections.<Entry>emptyList(), 0L);

    public final List<Entry> entries;
    public final long total;

    private BlueprintMissingSummary(List<Entry> entries, long total) {
        this.entries = entries;
        this.total = total;
    }

    public static BlueprintMissingSummary of(List<Entry> candidates) {
        List<Entry> kept = new ArrayList<Entry>();
        long total = 0L;
        for (Entry entry : candidates) {
            if (entry.missing > 0L) {
                kept.add(entry);
                total += entry.missing;
            }
        }
        if (kept.isEmpty()) {
            return EMPTY;
        }
        Collections.sort(kept, new Comparator<Entry>() {
            @Override
            public int compare(Entry left, Entry right) {
                return Long.compare(right.missing, left.missing);
            }
        });
        return new BlueprintMissingSummary(Collections.unmodifiableList(kept), total);
    }

    public int types() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public static final class Entry {
        /** 物品注册表 id；方块没有对应物品或模组未安装时为空。 */
        public final String iconId;
        public final String label;
        public final long missing;

        public Entry(String iconId, String label, long missing) {
            this.iconId = iconId == null ? "" : iconId;
            this.label = label == null ? "" : label;
            this.missing = missing;
        }
    }
}
