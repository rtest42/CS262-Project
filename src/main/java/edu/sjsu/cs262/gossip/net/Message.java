package edu.sjsu.cs262.gossip.net;

/**
 * Defines all message types that can be exchanged between gossip nodes.
 * <p>
 * This interface is sealed, meaning only explicitly permitted classes
 * can implement it.
 * <p>
 * Each message represents a communication event between two nodes.
 * Different gossip algorithms use different message types:
 * <p>
 * - Share: Used by the Push-Sum algorithm to transfer mass and weight.
 * - Request: Used by the Pairwise algorithm to initiate an exchange.
 * - Reply: Used by the Pairwise algorithm to complete an exchange.
 * - Busy: Used by the Pairwise algorithm when a receiver cannot participate.
 * - PairRequest: Used by the Hybrid algorithm to propose a push-sum exchange.
 * - PairReply: Used by the Hybrid algorithm to complete that exchange.
 * <p>
 * Because this is a sealed interface, Java can check whether
 * switch statements covering Message are exhaustive.
 */
public sealed interface Message {

    /**
     * Returns the ID of the node that sent this message.
     * <p>
     * Every message must contain the sender's ID so that the
     * receiving node knows where the message originated.
     *
     * @return ID of the sending node
     */
    int from();

    /**
     * Represents a Push-Sum mass transfer message.
     * <p>
     * The sender transfers half of its current sum (s) and weight (w)
     * to another node.
     * <p>
     * The receiving node adds the received values to its own mass.
     * <p>
     * The sender typically keeps the other half.
     *
     * @param from ID of the sending node
     * @param s sum component being transferred
     * @param w weight component being transferred
     */
    record Share(int from, double s, double w) implements Message {
    }

    /**
     * Represents a request to perform a Pairwise averaging exchange.
     * <p>
     * The sender proposes an exchange by sending its current value
     * and momentum to another node.
     * <p>
     * The receiver uses this information to calculate the exchange
     * and responds with either a Reply or Busy message.
     * <p>
     * The sequence number (seq) identifies the request so that
     * the sender can match the response to the correct exchange.
     *
     * @param from ID of the sending node
     * @param seq unique sequence number identifying the request
     * @param value sender's current estimated value
     * @param momentum sender's current momentum value
     */
    record Request(
            int from,
            int seq,
            double value,
            double momentum) implements Message {

        // The receiver uses seq to identify which request
        // a Reply or Busy message corresponds to.
    }

    /**
     * Represents the receiver's response to a Pairwise Request.
     * <p>
     * Instead of sending its entire new value, the receiver sends
     * the CHANGE that the initiating node must apply.
     * <p>
     * The receiver has already updated its own value using the
     * opposite change.
     * <p>
     * This allows both nodes to complete an averaging exchange
     * while preserving their combined sum.
     *
     * @param from ID of the sending node (the receiver of the request)
     * @param seq sequence number identifying the original request
     * @param delta change that the initiating node must apply
     */
    record Reply(int from, int seq, double delta) implements Message {

        // The initiating node applies delta to its current value.
        // This avoids replacing its value with an outdated absolute value
        // when other exchanges have occurred in the meantime.
    }

    /**
     * Represents a rejection of a Pairwise Request.
     * <p>
     * Sent when the receiving node is already participating
     * in another exchange and cannot accept a new request.
     * <p>
     * The sender can use this response to recognize that
     * its proposed exchange did not take place.
     *
     * @param from ID of the node rejecting the request
     * @param seq sequence number identifying the original request
     */
    record Busy(int from, int seq) implements Message {

        // This message communicates that the receiver is unavailable.
        // The sequence number identifies the rejected request.
    }

    /**
     * Represents a request to perform a Hybrid averaging exchange.
     * <p>
     * The initiator proposes averaging its current push-sum mass
     * (s, w) with the receiver's mass.
     * <p>
     * Unlike Share, the values in this message are copies of the
     * initiator's current mass, not mass being transferred.
     * <p>
     * The receiver uses these values to calculate the exchange
     * and responds with a PairReply.
     *
     * @param from ID of the initiating node
     * @param seq sequence number identifying the request
     * @param s initiator's current sum component
     * @param w initiator's current weight component
     */
    record PairRequest(
            int from,
            int seq,
            double s,
            double w) implements Message {

        // The receiver uses the supplied s and w values
        // to calculate the proposed averaging operation.
    }

    /**
     * Represents the receiver's response to a Hybrid PairRequest.
     * <p>
     * The receiver sends the changes (ds, dw) that the initiating
     * node must ADD to its own current sum and weight.
     * <p>
     * The receiver has already applied the opposite changes
     * to its own mass.
     * <p>
     * This allows the two nodes to complete the averaging exchange
     * while preserving their combined sum and weight.
     *
     * @param from ID of the responding node
     * @param seq sequence number identifying the original request
     * @param ds change in the sum component
     * @param dw change in the weight component
     */
    record PairReply(
            int from,
            int seq,
            double ds,
            double dw) implements Message {

        // The initiator applies ds and dw to its current mass.
        // The receiver has already made the corresponding opposite update.
    }
}
