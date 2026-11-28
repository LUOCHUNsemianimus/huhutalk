package com.huhutalk.common.contact;

import java.util.UUID;

public final class PlayerContactProtocol {
    public static final int PAGE_SIZE = 40;
    public static final int MAX_NAME = 256;
    public static final int MAX_PREFIX = 16;
    public enum Kind { SAVED, ONLINE, ADD, REMOVE }
    public enum Status { OK, INVALID_REQUEST, UNKNOWN_PLAYER, RATE_LIMITED }
    public record Entry(UUID id, String name) {}
    private PlayerContactProtocol() {}
}
