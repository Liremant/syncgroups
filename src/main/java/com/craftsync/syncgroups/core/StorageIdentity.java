package com.craftsync.syncgroups.core;

import java.util.HashMap;
import java.util.Map;

/** A mod's storage identity, not the address Minecraft sends to the network. */
record StorageIdentity(String key, String address, String name) {
    static StorageIdentity remembered(Group group, String key) {
        return new StorageIdentity(key, group.addressOf(key), group.nameOf(key));
    }

    Map<String, String> vars() {
        Map<String, String> vars = new HashMap<>();
        int colon = address.lastIndexOf(':');
        // A bracketed IPv6 literal without a port has colons, but not a port suffix.
        boolean port = colon > 0 && colon > address.lastIndexOf(']')
                && (address.startsWith("[") || colon == address.indexOf(':'));
        vars.put("server", address);
        vars.put("host", port ? address.substring(0, colon) : address);
        vars.put("port", port ? address.substring(colon + 1) : "");
        if (name != null) {
            vars.put("name", name);
        }
        return vars;
    }
}
