package app.lingxi.assistant.assistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.VideoProfile;

/** Device-reviewed TVBox 6.2.14 structure; no coordinate or script injection. */
final class HuaweiMovieVideoProfile implements VideoProfile {
    static final String PACKAGE = "com.huawei.himovceie";
    private static final String ID = PACKAGE + ":id/";

    @Override public boolean supports(String packageName) {
        return PACKAGE.equals(packageName);
    }

    @Override public boolean allowsDeterministicOuterLoop() {
        return true;
    }

    @Override public boolean isVerifiedHomePage(ScreenFacts facts) {
        return supports(facts.packageName()) && "ready".equals(homePageState(facts));
    }

    @Override public String homePageState(ScreenFacts facts) {
        if (hasResource(facts, "mSearchTitle")) return "search_present";
        if (hasResource(facts, "mGridViewFilter")) return "filter_present";
        if (!hasResource(facts, "mGridView")) return "missing_grid";
        if (!hasResource(facts, "mViewPager")) return "missing_pager";
        return "ready";
    }

    @Override public boolean isVerifiedResultsPage(ScreenFacts facts) {
        return supports(facts.packageName())
                && hasResource(facts, "mSearchTitle")
                && hasResultsGrid(facts)
                && !resultTitleNodes(facts).isEmpty();
    }

    @Override public boolean isSearchPending(ScreenFacts facts) {
        return supports(facts.packageName())
                && (hasResource(facts, "mSearchTitle") || hasResource(facts, "mGridViewWord"))
                && resultTitleNodes(facts).isEmpty();
    }

    @Override public boolean isDismissibleNotice(ScreenFacts facts) {
        int signals = noticeSignals(facts);
        return (signals & NOTICE_INSTRUCTION) != 0
                && ((signals & NOTICE_PANEL) != 0 || (signals & NOTICE_BUTTONS) == NOTICE_BUTTONS);
    }

    private static final int NOTICE_PANEL = 1;
    private static final int NOTICE_INSTRUCTION = 1 << 1;
    private static final int NOTICE_MORE_SOURCES = 1 << 2;
    private static final int NOTICE_QQ_GROUP = 1 << 3;
    private static final int NOTICE_BUTTONS = NOTICE_MORE_SOURCES | NOTICE_QQ_GROUP;

    /** Fixed structural bits only; used for device diagnosis without logging screen text. */
    private int noticeSignals(ScreenFacts facts) {
        if (!supports(facts.packageName())) return 0;
        int signals = 0;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if ("android:id/parentPanel".equals(candidate.resourceId())) signals |= NOTICE_PANEL;
            String ownLabel = candidate.ownText() + " " + candidate.ownDescription();
            if (ownLabel.contains("点击空白区域关闭公告")) signals |= NOTICE_INSTRUCTION;
            // The box accessibility service can omit the non-actionable parentPanel. Require
            // the explicit dismiss instruction plus either that panel or both exact reviewed
            // button identities; never dismiss a generic or merely similar dialog.
            if ("android:id/button2".equals(candidate.resourceId())
                    && candidate.clickable() && "更多接口".equals(candidate.text())) {
                signals |= NOTICE_MORE_SOURCES;
            }
            if ("android:id/button1".equals(candidate.resourceId())
                    && candidate.clickable() && "【进入QQ群】".equals(candidate.text())) {
                signals |= NOTICE_QQ_GROUP;
            }
        }
        return signals;
    }

    @Override public boolean isVerifiedDetailPage(ScreenFacts facts) {
        return supports(facts.packageName()) && !isVerifiedFullscreen(facts)
                && hasResource(facts, "tvName")
                && (hasResource(facts, "tvType") || hasVerifiedSeriesMetadata(facts))
                && (hasResource(facts, "previewPlayerPlace")
                || previewNode(facts) != null || firstEpisode(facts) != null);
    }

    @Override public boolean isVerifiedFullscreen(ScreenFacts facts) {
        if (!supports(facts.packageName())) return false;
        ScreenFacts.Candidate player = resource(facts, "previewPlayer");
        ScreenFacts.Candidate video = resource(facts, "mVideoView");
        return playerContainerUsable(player) && playerContainerUsable(video)
                && fullScreen(player) && fullScreen(video);
    }

    @Override public boolean isPreviewPlaying(
            ScreenFacts facts, ScreenFacts.Candidate preview) {
        if (!isVerifiedDetailPage(facts) || preview == null
                || !isResource(preview, "previewPlayerBlock")) return false;
        ScreenFacts.Candidate player = resource(facts, "previewPlayer");
        ScreenFacts.Candidate video = resource(facts, "mVideoView");
        // A static cover has no verified player/video pair. Their presence authorizes only
        // the known preview tap, never a claim that playback itself has been verified.
        return playerContainerUsable(player) && playerContainerUsable(video)
                && !fullScreen(player) && !fullScreen(video) && contains(preview, video);
    }

    @Override public ScreenFacts.Candidate uniqueResult(
            ScreenFacts facts, String targetTitle, String contentType) {
        if (!isVerifiedResultsPage(facts)) return null;
        List<ScreenFacts.Candidate> titles = resultTitleNodes(facts);
        ScreenFacts.Candidate firstExact = null;
        for (ScreenFacts.Candidate title : titles) {
            if (GoalSpec.sameTitle(title.text(), targetTitle)) {
                ScreenFacts.Candidate card = containingCard(facts, title);
                if (card != null && firstExact == null) firstExact = card;
            }
        }
        if (firstExact != null) {
            // Preserve the first exact card unless its note is only a generic movie/quality
            // label and a later exact card explicitly proves the requested series type.
            // A first card marked “剧集” always wins; detail verification remains mandatory.
            if ("TV_SERIES".equals(contentType)
                    && isGenericMovieNote(resultNote(facts, firstExact))) {
                for (ScreenFacts.Candidate title : titles) {
                    if (!GoalSpec.sameTitle(title.text(), targetTitle)) continue;
                    ScreenFacts.Candidate card = containingCard(facts, title);
                    if (card == null || card.nodeId() == firstExact.nodeId()) continue;
                    if (isSeriesNote(resultNote(facts, card))) return card;
                }
            }
            return firstExact;
        }
        // If no exact title is visible, only a numeric edition such as “西游记86版” or
        // “红楼梦1987版” is eligible. Sequels, other seasons and lookalike titles are not.
        for (ScreenFacts.Candidate title : titles) {
            if (isNumericEdition(targetTitle, title.text())) {
                ScreenFacts.Candidate card = containingCard(facts, title);
                if (card != null) return card;
            }
        }
        return null;
    }

    @Override public ScreenFacts.Candidate previewNode(ScreenFacts facts) {
        ScreenFacts.Candidate preview = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (!isResource(candidate, "previewPlayerBlock")) continue;
            if (!usable(candidate) || !candidate.clickable() || preview != null) return null;
            preview = candidate;
        }
        return preview;
    }

    @Override public ScreenFacts.Candidate resultsScroll(ScreenFacts facts) {
        if (!isVerifiedResultsPage(facts)) return null;
        ScreenFacts.Candidate grid = resource(facts, "mGridView");
        if (grid == null) grid = resource(facts, "mGridViewFilter");
        if (!usable(grid) || grid.right() - grid.left() < 400
                || grid.bottom() - grid.top() < 400) {
            return null;
        }
        return grid;
    }

    @Override public boolean shouldRevealEarlierResults(ScreenFacts facts) {
        // FastSearchActivity keeps its GridView offset when the same title is searched again
        // or a detail page returns. Normalize toward the first page once before choosing;
        // an already-top grid is allowed to report NO_CHANGE and continue without a repeat.
        return isVerifiedResultsPage(facts) && resultsScroll(facts) != null;
    }

    @Override public ScreenFacts.Candidate firstEpisode(ScreenFacts facts) {
        ScreenFacts.Candidate episode = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (!isResource(candidate, "tvSeries") || !usable(candidate)) continue;
            String label = candidate.text().trim();
            if (!label.matches("(?:第)?0*1(?:集)?")) continue;
            ScreenFacts.Candidate card = containingCard(facts, candidate);
            if (card == null) continue;
            if (episode != null) return null;
            episode = card;
        }
        return episode;
    }

    @Override public PlaybackEvidence playbackEvidence(ScreenFacts facts) {
        if (!isVerifiedFullscreen(facts)) return PlaybackEvidence.UNKNOWN;
        if (facts.isLoading() || facts.hasError()) return PlaybackEvidence.NO;
        // The full-screen video surface proves layout, not decoded/advancing frames.
        return PlaybackEvidence.UNKNOWN;
    }

    @Override public String unrecognizedPageState(ScreenFacts facts) {
        ScreenFacts.Candidate player = resource(facts, "previewPlayer");
        ScreenFacts.Candidate video = resource(facts, "mVideoView");
        return "unrecognized page player=" + (player != null)
                + " video=" + (video != null)
                + " player_bounds=" + (player != null && fullScreen(player))
                + " video_bounds=" + (video != null && fullScreen(video))
                + " title=" + hasResource(facts, "tvName")
                + " type=" + hasResource(facts, "tvType")
                + " notice_signals=" + noticeSignals(facts)
                + " nodes=" + facts.candidates().size();
    }

    @Override public TargetEvidence targetEvidence(
            ScreenFacts facts, String targetTitle, String contentType) {
        if (!isVerifiedDetailPage(facts) && !isVerifiedFullscreen(facts)) {
            return TargetEvidence.UNKNOWN;
        }
        String title = null;
        String type = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (title == null && isResource(candidate, "tvName")) title = candidate.text();
            if (type == null && isResource(candidate, "tvType")) type = candidate.text();
        }
        boolean explicitType = type != null;
        if (type == null && hasVerifiedSeriesMetadata(facts)) {
            type = resource(facts, "tvDes").text();
        }
        if (title == null || type == null) return TargetEvidence.UNKNOWN;
        if (!hasTargetTitle(facts, targetTitle)) return TargetEvidence.NO;
        boolean seriesStructure = hasSeriesStructure(facts);
        boolean typeMatches = "TV_SERIES".equals(contentType)
                ? explicitType
                    ? type.contains("电视") || type.contains("国产剧") || type.contains("连续剧")
                        || seriesStructure
                    : hasVerifiedSeriesMetadata(facts)
                : "MOVIE".equals(contentType) && explicitType && type.contains("电影");
        if (typeMatches) return TargetEvidence.YES;
        // Missing genre keywords are unknown, not proof that the selected title is wrong.
        // Only an explicit opposite media type is negative evidence. VideoSkill may still
        // allow the independently verified preview tap for an exact-title UNKNOWN page.
        if ("TV_SERIES".equals(contentType) && explicitType
                && (type.contains("电影") || type.contains("剧情片"))) {
            return TargetEvidence.NO;
        }
        if ("MOVIE".equals(contentType) && (seriesStructure || explicitType
                && (type.contains("电视") || type.contains("国产剧") || type.contains("连续剧")))) {
            return TargetEvidence.NO;
        }
        return TargetEvidence.UNKNOWN;
    }

    @Override public boolean hasTargetTitle(ScreenFacts facts, String targetTitle) {
        if (!isVerifiedDetailPage(facts) && !isVerifiedFullscreen(facts)) return false;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (isResource(candidate, "tvName")
                    && (GoalSpec.sameTitle(candidate.text(), targetTitle)
                    || isNumericEdition(targetTitle, candidate.text()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasVerifiedSeriesMetadata(ScreenFacts facts) {
        ScreenFacts.Candidate description = resource(facts, "tvDes");
        if (description == null || !hasSeriesStructure(facts)) return false;
        String text = description.text();
        return text.contains("电视") || text.contains("国产剧") || text.contains("连续剧");
    }

    private static boolean hasSeriesStructure(ScreenFacts facts) {
        if (hasResource(facts, "mNumberClassification")) return true;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (isResource(candidate, "tvSeries") && usable(candidate)
                    && candidate.text().trim().matches("(?:第)?\\d+(?:集)?")) {
                return true;
            }
        }
        return false;
    }

    private static String resultNote(ScreenFacts facts, ScreenFacts.Candidate card) {
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (isResource(candidate, "tvNote") && contains(card, candidate)) {
                return candidate.text().trim();
            }
        }
        return "";
    }

    private static boolean isGenericMovieNote(String note) {
        String normalized = note.toLowerCase(Locale.ROOT);
        return normalized.startsWith("hd") || note.contains("电影") || note.contains("剧情片");
    }

    private static boolean isSeriesNote(String note) {
        return note.contains("剧集") || note.contains("完结") || note.contains("电视剧")
                || note.contains("连续剧") || note.contains("国产剧")
                || note.matches(".*第?\\d+集.*");
    }

    private static List<ScreenFacts.Candidate> resultTitleNodes(ScreenFacts facts) {
        List<ScreenFacts.Candidate> titles = new ArrayList<>();
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (isResource(candidate, "tvName") && usable(candidate)
                    && containingCard(facts, candidate) != null) {
                titles.add(candidate);
            }
        }
        return titles;
    }

    private static boolean hasResultsGrid(ScreenFacts facts) {
        return hasResource(facts, "mGridView") || hasResource(facts, "mGridViewFilter");
    }

    private static ScreenFacts.Candidate containingCard(
            ScreenFacts facts, ScreenFacts.Candidate title) {
        ScreenFacts.Candidate best = null;
        long bestArea = Long.MAX_VALUE;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (!usable(candidate) || !candidate.clickable() || !contains(candidate, title)) {
                continue;
            }
            long area = (long) (candidate.right() - candidate.left())
                    * (candidate.bottom() - candidate.top());
            if (area > 0 && area < bestArea) {
                best = candidate;
                bestArea = area;
            }
        }
        return best;
    }

    private static boolean isNumericEdition(String targetTitle, String candidateTitle) {
        String target = GoalSpec.normalizeTitle(targetTitle);
        String candidate = GoalSpec.normalizeTitle(candidateTitle);
        if (target.isEmpty() || !candidate.startsWith(target)) return false;
        String suffix = candidate.substring(target.length());
        return suffix.matches("(?:\\d{2}|\\d{4})版")
                || suffix.matches("(?:19|20)\\d{2}年版");
    }

    private static boolean contains(
            ScreenFacts.Candidate parent, ScreenFacts.Candidate child) {
        return parent.left() <= child.left() && parent.top() <= child.top()
                && parent.right() >= child.right() && parent.bottom() >= child.bottom();
    }

    private static boolean fullScreen(ScreenFacts.Candidate candidate) {
        return candidate.left() <= 20 && candidate.top() <= 20
                && candidate.right() >= 980 && candidate.bottom() >= 980;
    }

    private static boolean usable(ScreenFacts.Candidate candidate) {
        return candidate != null && candidate.enabled() && candidate.visible();
    }

    private static boolean playerContainerUsable(ScreenFacts.Candidate candidate) {
        // TVBox's SurfaceView containers can report visibleToUser=false while their decoded
        // content is actually on screen; enabled can be equally stale on the non-actionable
        // container. NodeIndex already retained only on-screen bounds. The exact package/
        // version, resource pair and geometry remain mandatory. This recognizes layout only:
        // it never authorizes a tap or claims decoded playback.
        return candidate != null;
    }

    private static boolean hasResource(ScreenFacts facts, String name) {
        return resource(facts, name) != null;
    }

    private static ScreenFacts.Candidate resource(ScreenFacts facts, String name) {
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (isResource(candidate, name)) return candidate;
        }
        return null;
    }

    private static boolean isResource(ScreenFacts.Candidate candidate, String name) {
        return candidate != null && (ID + name).equals(candidate.resourceId());
    }
}
