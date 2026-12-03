package io.github.vineetsaharan.orchestrator.audit;

/**
 * Outcome of checking an audit log's hash chain.
 *
 * @param valid           true when every entry checked out
 * @param recordsChecked  how many entries were read
 * @param firstBadSeq     sequence number where the chain first broke, or -1 when valid
 * @param problem         human-readable reason, or null when valid
 */
public record ChainVerification(boolean valid, long recordsChecked, long firstBadSeq, String problem) {

    public static ChainVerification ok(long recordsChecked) {
        return new ChainVerification(true, recordsChecked, -1, null);
    }

    public static ChainVerification broken(long recordsChecked, long firstBadSeq, String problem) {
        return new ChainVerification(false, recordsChecked, firstBadSeq, problem);
    }
}
