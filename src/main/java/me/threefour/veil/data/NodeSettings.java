package me.threefour.veil.data;

/**
 * Per-door settings controlled by the owner.
 */
public class NodeSettings {

    /** Close the source door automatically after the authorized player crosses. */
    public boolean autoClose = true;

    /**
     * When true the portal window is completely suppressed — the player simply
     * walks through the door as if it were a normal teleporting threshold.
     * Maximises secrecy at the cost of visual drama.
     */
    public boolean stealthMode = false;

    /**
     * When true the portal window stays open a tick longer so the owner can
     * show off the peek-through effect in architectural builds.
     */
    public boolean visiblePreview = false;

    /** Allow key-holders to override the default link destination. */
    public boolean allowKeyOverride = true;

    /** Copy constructor (used when cloning a node for edits). */
    public NodeSettings copy() {
        NodeSettings s = new NodeSettings();
        s.autoClose = this.autoClose;
        s.stealthMode = this.stealthMode;
        s.visiblePreview = this.visiblePreview;
        s.allowKeyOverride = this.allowKeyOverride;
        return s;
    }
}
