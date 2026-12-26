package dev.shopnest.refund;

public record PolicyTerms(
    String version, long directPaise, long capPaise, long twoVotePaise, int windowSeconds, int returnDays, String signature) {}
