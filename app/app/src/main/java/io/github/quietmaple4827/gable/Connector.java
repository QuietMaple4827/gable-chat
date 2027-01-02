package io.github.quietmaple4827.gable;

import java.util.List;

/** One messaging service. Each service (Telegram, WhatsApp, later Signal...) is one of these. */
interface Connector {
    /** Short tag shown next to each chat, e.g. "TG". */
    String tag();
    String name();
    boolean ready();
    void sendText(Store.Chat chat, String text);
    void sendPhoto(Store.Chat chat, String path, int width, int height, String caption);
    void sendVideo(Store.Chat chat, Video video, String caption);
    /** Sends text naming people in a group: each is {id, name}, and the text holds "@name". */
    void sendMention(Store.Chat chat, String text, List<String[]> people);
    /** Asks who is in a group; the answer arrives through ConnectorService.members. */
    void requestMembers(Store.Chat chat);
    /** Sets your choices on a poll, all of them at once. */
    void vote(Store.Chat chat, Store.Message poll, List<Integer> choices);
    /** Sends a voice note, an Ogg Opus file recorded here. */
    void sendVoice(Store.Chat chat, String path, int seconds);
    /** Puts an emoji on a message; an empty one takes yours off. */
    void react(Store.Chat chat, Store.Message message, String emoji);
    /** Deletes one of your own messages for everyone in the chat. */
    void deleteForEveryone(Store.Chat chat, Store.Message message);
    /** Changes the words of one of your own recent messages. */
    void editText(Store.Chat chat, Store.Message message, String text);
    /** Sends text that quotes an earlier message. */
    void sendReply(Store.Chat chat, String text, Store.Message to);
    void loadHistory(String chatId);
    /** Sets the service's own disappearing-message timer, for everyone in the chat. */
    void setTimer(Store.Chat chat, int seconds);
    /** Blocks or unblocks the person on the account; tells the service once it has happened. */
    void block(Store.Chat chat, boolean on);
    /** Fetches the chat's profile picture into Avatars.file, empty if there is none. */
    void loadPicture(Store.Chat chat);
    /** Deletes a one-to-one chat from the user's own account; the other person keeps theirs. */
    void deleteChat(Store.Chat chat, Store.Message last);
    /** Marks incoming messages seen; the sender is told only if tell is set. */
    void markRead(String chatId, List<Store.Message> messages, boolean tell);
    /** Asks for the contact list; it arrives through ConnectorService.contact. */
    void requestContacts();
    /** Checks whether one chosen person, known by phone number, is on this service. */
    void lookup(String phone);
    void setNetwork(String type);
}
