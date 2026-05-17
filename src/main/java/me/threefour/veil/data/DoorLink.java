package me.threefour.veil.data;

/**
 * Represents a directional connection between two door nodes.
 * A bidirectional link is modelled as two DoorLink records sharing
 * a parent/child relationship — but for MVP we store both directions
 * simply as two separate link entries if the owner requests bidirectionality.
 */
public class DoorLink {

    /** Unique identifier for this link. */
    public String linkId;

    /** nodeId of the source door. */
    public String sourceNodeId;

    /** nodeId of the destination door. */
    public String destinationNodeId;

    /**
     * When true this link record was created as the "return" half of a
     * bidirectional pair.  The sibling link id is stored for reference.
     */
    public boolean isReturnLink = false;

    /** Link id of the paired return link, or null for one-way links. */
    public String siblingLinkId = null;

    /** When false the link is suspended (door falls back to vanilla). */
    public boolean enabled = true;

    /**
     * Set to true when the destination node can no longer be confirmed
     * (e.g. the door block was destroyed).  The owner gets a private notice.
     */
    public boolean broken = false;
}
