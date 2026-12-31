package io.github.quietmaple4827.gable;

import java.util.HashMap;
import java.util.Map;

/** A person, with the chat ID for each service they are known to be on. */
final class Contact {
    String name = "";
    String phone = "";
    /** Service tag to the service's ID for this person. */
    final Map<String, String> ids = new HashMap<>();
}
