package app.lingxi.assistant.screen;

/** Change classification between two screen observations; timeout is a wait reason, not success. */
public enum ChangeKind {
    PAGE_CHANGED,
    FOCUS_CHANGED,
    CONTENT_CHANGED,
    LOADING,
    NO_CHANGE,
    BOUNDARY,
    MISMATCH,
    UNKNOWN
}
