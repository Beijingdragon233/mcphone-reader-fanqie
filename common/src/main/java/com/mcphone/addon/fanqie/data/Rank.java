package com.mcphone.addon.fanqie.data;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 发现页榜单目录，对应 fanqie-desktop 的 {@code rank.rs}。 */
public final class Rank {

    /** cell 榜单：id / 名称 / 说明 / (cell_id, cell_sub_id)；cell 为 null 表示走官网巅峰榜。 */
    public record Board(String id, String name, String desc, String cellId, long subId) {}

    public static final String RANK_CELL = "6800923207869136909";
    public static final String AUDIO_CELL = "6812858334333370375";

    public static final List<Board> BOARDS = List.of(
            new Board("recommend", "推荐榜", "根据实时阅读热度排行 · 实时更新", RANK_CELL, 0),
            new Board("finish", "完本榜", "根据实时阅读人气排行 · 实时更新", RANK_CELL, 1),
            new Board("tomato", "番茄榜", "番茄小说官方权威榜单", RANK_CELL, 2),
            new Board("dark_horse", "黑马榜", "根据昨日新增阅读人数排行", RANK_CELL, 3),
            new Board("hot_search", "热搜榜", "根据昨日搜索次数排行", RANK_CELL, 4),
            new Board("audio_hot", "听书榜", "根据实时听书热度排行 · 实时更新", AUDIO_CELL, 0),
            new Board("top", "巅峰榜", "番茄综合得分排行", null, 0),
            new Board("male_pick", "男频高分", "男频口碑好书", "6862907148259557384", 0),
            new Board("male_new", "男频新上", "最新上架 · 热门飙升", "6862911337765273608", 0),
            new Board("female_pick", "女频高分", "女频口碑好书", "6862908054241804295", 0),
            new Board("female_new", "女频新上", "最新上架 · 热门飙升", "6862913558984785934", 0));

    private Rank() {}

    public static Board find(String id) {
        for (Board board : BOARDS) {
            if (board.id().equals(id)) {
                return board;
            }
        }
        return null;
    }

    /** 巅峰榜一次拉全（官网接口 limit=200），本地按页切；其余 cell 榜单服务端不分页。 */
    private static final int PAGE_SIZE = 30;
    private static final long TOP_CACHE_MS = 10 * 60 * 1000L;

    private static List<WebApi.WebBook> topCache;
    private static long topCacheAt;

    /**
     * 取某个榜单的第 {@code pageIndex} 页（从 0 开始）。
     *
     * <p>App 书城的 cell 榜单服务端一次给全 30 本左右，offset / limit 都不起作用，
     * 所以只有第 0 页有数据，之后返回空列表——阅读器据此停止「加载更多」，不会重复第一页。
     * 巅峰榜走官网接口，能一次拿到 200 本，按 30 本一页本地切。</p>
     */
    public static List<WebApi.WebBook> fetch(Board board, int pageIndex) throws IOException {
        if (board == null || pageIndex < 0) {
            return new ArrayList<>();
        }
        if (board.cellId() != null) {
            return pageIndex == 0 ? WebApi.rankCell(board.cellId(), board.subId()) : new ArrayList<>();
        }

        List<WebApi.WebBook> all = topAll();
        int from = pageIndex * PAGE_SIZE;
        if (from >= all.size()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(all.subList(from, Math.min(from + PAGE_SIZE, all.size())));
    }

    private static synchronized List<WebApi.WebBook> topAll() throws IOException {
        if (topCache != null && System.currentTimeMillis() - topCacheAt < TOP_CACHE_MS) {
            return topCache;
        }
        List<WebApi.WebBook> all = WebApi.rankTop();
        topCache = all;
        topCacheAt = System.currentTimeMillis();
        return all;
    }
}
