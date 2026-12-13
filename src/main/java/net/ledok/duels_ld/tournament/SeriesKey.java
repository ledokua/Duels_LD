package net.ledok.duels_ld.tournament;

/**
 * Keys for runtime maps that hold series: series ids ("r1s1", "p3") repeat in every tournament, so the key carries
 * the tournament id too ({@code "t3/r1s1"}). Pure, unit tested.
 */
public final class SeriesKey {
    private SeriesKey() {
    }

    public static String of(String tournamentId, String seriesId) {
        return tournamentId + "/" + seriesId;
    }

    public static String of(Tournament t, Series s) {
        return of(t.id, s.id);
    }
}
