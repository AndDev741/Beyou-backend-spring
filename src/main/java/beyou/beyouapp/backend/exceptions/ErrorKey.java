package beyou.beyouapp.backend.exceptions;

public enum ErrorKey {
    CATEGORY_IN_USE,
    CATEGORY_NOT_FOUND,
    CATEGORY_NOT_OWNED,
    CATEGORY_CREATE_FAILED,
    CATEGORY_EDIT_FAILED,
    CATEGORY_DELETE_FAILED,
    HABIT_NOT_FOUND,
    HABIT_NOT_OWNED,
    HABIT_CREATE_FAILED,
    HABIT_EDIT_FAILED,
    HABIT_DELETE_FAILED,
    HABIT_IN_ROUTINE,
    TASK_NOT_FOUND,
    TASK_NOT_OWNED,
    TASK_CREATE_FAILED,
    TASK_EDIT_FAILED,
    TASK_DELETE_FAILED,
    TASK_IN_ROUTINE,
    GOAL_NOT_FOUND,
    GOAL_NOT_OWNED,
    GOAL_CREATE_FAILED,
    GOAL_EDIT_FAILED,
    GOAL_DELETE_FAILED,
    // Nested goals: the parent would make the goal its own ancestor
    GOAL_PARENT_CYCLE,
    // Nested goals: the chain would be deeper than GoalService.MAX_DEPTH levels
    GOAL_DEPTH_EXCEEDED,
    // Archived goals: a new sub-goal, or a moved one, under a goal that has been put away
    GOAL_PARENT_ARCHIVED,
    // Calendar tasks. A task that belongs to someone else answers this too, so the key never
    // says which ids exist. Answered as 404, unlike the older domains' not-found keys, which
    // answer 400 because their clients were written against that (GlobalExceptionHandler).
    CALENDAR_TASK_NOT_FOUND,
    // GET /calendar with a bound missing, 'to' before 'from', or more days than one read may span.
    CALENDAR_RANGE_INVALID,
    // Quick notes (the Ideas board). Someone else's note answers this too, as 404, like the
    // calendar's key above.
    QUICK_NOTE_NOT_FOUND,
    // Creating or restoring a note when QuickNote.MAX_ACTIVE are already on the board. 409:
    // the request is fine, the board is full. Archiving a note makes room.
    QUICK_NOTE_LIMIT_REACHED,
    // "Make it a task" on a note that already became one. 409, and no second task is made.
    QUICK_NOTE_ALREADY_CONVERTED,
    // Second Brain. A fact or a question that belongs to someone else answers its NOT_FOUND key
    // too, as 404, like the quick notes' key above.
    SECOND_BRAIN_FACT_NOT_FOUND,
    // A new fact when SecondBrainFact.MAX_PER_USER are already kept. 409: the request is fine,
    // the profile is full. Deleting a fact makes room.
    SECOND_BRAIN_FACT_LIMIT_REACHED,
    SECOND_BRAIN_QUESTION_NOT_FOUND,
    // Answering or skipping a question that was already answered or skipped. 409.
    SECOND_BRAIN_QUESTION_CLOSED,
    // A memory note that is not the caller's, or does not exist. 404, like the facts' key.
    SECOND_BRAIN_NOTE_NOT_FOUND,
    // Keeping or discarding a sentence the old hidden note does not hold (any more). 404.
    SECOND_BRAIN_OLD_NOTE_LINE_NOT_FOUND,
    // A weekly review that is not the caller's, or does not exist. 404, like the facts' key.
    SECOND_BRAIN_REVIEW_NOT_FOUND,
    // Setting the intention on a review that is not the last closed week's. 409: an intention is
    // for the week ahead, and that review's week ahead is already over.
    SECOND_BRAIN_REVIEW_CLOSED,
    MOOD_NOT_FOUND,
    // A mood is a report, not a plan: MoodService refuses days after the owner's today.
    MOOD_FUTURE_DATE,
    MOOD_SAVE_FAILED,
    MOOD_DELETE_FAILED,
    ROUTINE_NOT_FOUND,
    ROUTINE_NOT_OWNED,
    ROUTINE_NAME_REQUIRED,
    ROUTINE_SECTION_REQUIRED,
    ROUTINE_SECTION_NOT_FOUND,
    ROUTINE_ITEM_NOT_FOUND,
    ROUTINE_SECTION_NAME_REQUIRED,
    ROUTINE_SECTION_START_REQUIRED,
    // LIST routines: the item list is what ROUTINE_SECTION_REQUIRED is to a DAILY one.
    ROUTINE_ITEMS_REQUIRED,
    // An entry naming neither a habit nor a task, or naming both.
    ROUTINE_ITEM_AMBIGUOUS,
    // Sections sent for a LIST routine, or items sent for a DAILY one.
    ROUTINE_SHAPE_MISMATCH,
    // A check or skip on a day the item's own days leave out (ItemGroup.days)
    ROUTINE_ITEM_NOT_ACTIVE_ON_DAY,
    ITEM_END_BEFORE_START,
    ITEM_START_OUT_OF_SECTION,
    ITEM_END_OUT_OF_SECTION,
    SCHEDULE_NOT_FOUND,
    ITEM_GROUP_REQUIRED,
    DOCS_TOPIC_NOT_FOUND,
    DOCS_BLOG_NOT_FOUND,
    DOCS_IMPORT_FAILED,
    USER_NOT_FOUND,
    INVALID_REQUEST,
    PASSWORD_RESET_TOKEN_INVALID,
    PASSWORD_RESET_TOKEN_EXPIRED,
    PASSWORD_RESET_TOKEN_USED,
    PASSWORD_RESET_NOT_ALLOWED,
    PASSWORD_RESET_TOO_MANY_REQUESTS,

    // Account deletion: the emailed code that has to come back before anything is destroyed
    DELETION_CODE_INVALID,
    DELETION_CODE_EXPIRED,
    DELETION_CODE_TOO_MANY_ATTEMPTS,
    DELETION_CODE_TOO_MANY_REQUESTS,
    ACCOUNT_DELETE_FAILED,
    SNAPSHOT_NOT_FOUND,
    SNAPSHOT_NOT_OWNED,
    SNAPSHOT_CHECK_NOT_FOUND,
    SNAPSHOT_CHECK_NOT_IN_SNAPSHOT,
    EMAIL_NOT_VERIFIED,
    EXTERNAL_SERVICE_ERROR,
    UNEXPECTED_ERROR,
    DATA_CONFLICT,
    JWT_NOT_FOUND,
    JWT_INVALID,
    AUTH_HEADER_INVALID,
    REFRESH_TOKEN_NOT_FOUND,
    REFRESH_TOKEN_EXPIRED,
    REFRESH_TOKEN_INVALID,
    GOOGLE_OAUTH_FAILED,
    RATE_LIMIT_EXCEEDED,
    PHOTO_UPLOAD_NO_FILE,
    PHOTO_UPLOAD_INVALID_TYPE,
    PHOTO_UPLOAD_TOO_LARGE,
    PHOTO_UPLOAD_CORRUPT,
    PHOTO_DELETE_FAILED,
    CHAT_NOT_FOUND,
    CHAT_NOT_OWNED,
    CHAT_DELETE_FAILED,
    FEEDBACK_NOT_FOUND,
    FEEDBACK_NOT_OWNED,
    FEEDBACK_CREATE_FAILED,
    FEEDBACK_REPLY_FAILED,
    FEEDBACK_ATTACHMENT_NO_FILE,
    FEEDBACK_ATTACHMENT_INVALID_TYPE,
    FEEDBACK_ATTACHMENT_TOO_LARGE,
    FEEDBACK_ATTACHMENT_CORRUPT,
    FEEDBACK_ATTACHMENT_STORE_FAILED,
    FEEDBACK_ATTACHMENT_LIMIT_REACHED,
    FEEDBACK_ATTACHMENT_NOT_FOUND,
    AI_UNAVAILABLE,
    FEDERATED_IDENTITY_ALREADY_LINKED,
    FEDERATED_IDENTITY_ISSUER_ALREADY_LINKED,
    OIDC_PROVIDER_UNKNOWN,
    OIDC_TOKEN_INVALID,
    // Federated sign-in verified the identity, but it may not enter on its own: the issuer's
    // word on the address is not trusted, or the address belongs to an account that exists.
    // Answered as a 403 with the reason and the provider in details. Not an error to retry:
    // the client asks the person to sign in their usual way and link the provider from settings.
    FEDERATED_LINK_REQUIRED,
    // Focus mode micro-tasks. Separate keys for the same reason as the notebook's below.
    FOCUS_MICRO_TASK_NOT_FOUND,
    FOCUS_MICRO_TASK_NOT_OWNED,
    // Study notebook. Not-owned and not-found stay separate keys like every other domain,
    // even though both answer 400, because the client words them differently.
    NOTEBOOK_PAGE_NOT_FOUND,
    NOTEBOOK_PAGE_NOT_OWNED,
    // The id named a page where only a topic (a root) makes sense, or the other way round.
    NOTEBOOK_TOPIC_REQUIRED,
    // Archiving a topic an active study cycle plans (the topic or a page inside it is a subject).
    // Details name the cycle; the person takes the topic out of it, or archives the cycle, first.
    NOTEBOOK_TOPIC_IN_CYCLE,
    // A page of an archived topic named as a study cycle's subject.
    NOTEBOOK_TOPIC_ARCHIVED,
    // Putting the page on this board would make it reachable from itself.
    NOTEBOOK_BOARD_CYCLE,
    NOTEBOOK_NODE_NOT_FOUND,
    // The page is already a node on this board.
    NOTEBOOK_NODE_DUPLICATE,
    // An edge between nodes of different boards, or a section used as an endpoint.
    NOTEBOOK_EDGE_INVALID,
    NOTEBOOK_EDGE_NOT_FOUND,
    NOTEBOOK_CARD_NOT_FOUND,
    NOTEBOOK_SOURCE_NOT_FOUND,
    NOTEBOOK_SOURCE_TOO_LARGE,
    // The PDF could not be parsed, or held no text (a scan without OCR).
    NOTEBOOK_SOURCE_UNREADABLE,
    // A link the server refuses to fetch: not http(s), or pointing inside a private network.
    NOTEBOOK_SOURCE_URL_REFUSED,
    NOTEBOOK_SOURCE_FETCH_FAILED,
    // The server restarted while the source was being read. PDFs are not kept, so it has to
    // be added again.
    NOTEBOOK_SOURCE_INTERRUPTED,
    NOTEBOOK_SOURCE_LIMIT_REACHED,
    NOTEBOOK_OUTPUT_NOT_FOUND,
    // An AI action on a page with no text of its own and no sources to read. The study-room
    // chat never raises it: it answers from the model's own knowledge then.
    NOTEBOOK_NOTHING_TO_STUDY,
    // Roadmap drafts for "New topic with AI" (RoadmapDraftService).
    NOTEBOOK_DRAFT_NOT_FOUND,
    NOTEBOOK_DRAFT_NOT_OWNED,
    // The model is still writing this draft; it takes no redraft and no ticks until it ends.
    NOTEBOOK_DRAFT_BUSY,
    NOTEBOOK_DRAFT_LIMIT_REACHED,
    // The server restarted while the model was writing the draft. Drafting again works.
    NOTEBOOK_DRAFT_INTERRUPTED,
    // "Find sources for me": no search provider is configured, or the search did not answer.
    NOTEBOOK_DISCOVERY_UNAVAILABLE,
    NOTEBOOK_DISCOVERY_FAILED,
    // The page's document was written since the editor read it (another device, another tab, the
    // assistant). The editor reads the page again and merges before saving.
    NOTEBOOK_CONTENT_CONFLICT,
    // The book reader (V48). A stored book counts against a per-account quota of 1 GB.
    NOTEBOOK_BOOK_QUOTA_REACHED,
    // The source has no stored file: a PDF added before files were kept, a link, or pasted text.
    NOTEBOOK_BOOK_FILE_MISSING,
    // The file attached to an old PDF source has a different number of pages than the one read
    // before, so it is not the same book and the chunks already stored would point at wrong pages.
    NOTEBOOK_BOOK_PAGES_MISMATCH,
    // The signed book link is wrong or past its expiry. The client asks for a new one.
    NOTEBOOK_BOOK_LINK_EXPIRED,
    NOTEBOOK_HIGHLIGHT_NOT_FOUND,
    NOTEBOOK_HIGHLIGHT_LIMIT_REACHED,
    // Study cycles (StudyCycleService). Not-owned and not-found stay separate, like the notebook's.
    STUDY_CYCLE_NOT_FOUND,
    STUDY_CYCLE_NOT_OWNED,
    // A subject is, contains, or sits inside a subject of another active cycle. The refusal
    // names both in details (topicId: the one asked for; cycleId, cycleName: the cycle holding
    // the other; takenTopicId, takenTopicTitle: the subject it holds) so the client can say which.
    STUDY_CYCLE_TOPIC_TAKEN,
    // Two subjects of one request overlap: one is a page inside the other. details carries
    // ancestorId and descendantId. Exactly the same page twice stays INVALID_REQUEST.
    STUDY_CYCLE_TOPIC_OVERLAP,
    // Ten active cycles per account, thirty topics or sixty blocks per cycle.
    STUDY_CYCLE_LIMIT,
    // Also the answer for another user's session: nothing about it is the caller's to learn.
    STUDY_SESSION_NOT_FOUND,
    // A manual session dated in the future or more than 30 days back, on the owner's calendar.
    STUDY_SESSION_DATE,
    // Outside apps (V50). The server has no Google client, or the switch is off.
    CONNECTION_UNAVAILABLE,
    // The return from Google carries a state this account did not start, or one that expired.
    CONNECTION_TICKET_INVALID,
    // Google refused the code, or granted nothing Beyou asked for.
    CONNECTION_OAUTH_FAILED,
    // The level asked for needs scopes Google has not granted: the client starts a consent trip.
    CONNECTION_CONSENT_NEEDED,
    // No Google account is connected, or Google no longer honours the stored grant.
    CONNECTION_NOT_CONNECTED,
    // The Calendar or Gmail API is switched off in Beyou's Google Cloud project.
    GOOGLE_API_DISABLED,
    GOOGLE_REQUEST_FAILED,
    // A message or event id Google does not know.
    GOOGLE_ITEM_NOT_FOUND,
    // The approval queue. Also the answer for another user's approval.
    APPROVAL_NOT_FOUND,
    // Already approved, rejected or failed.
    APPROVAL_CLOSED,
    // Its moment passed: the event's start, or a week for a mail.
    APPROVAL_EXPIRED,
    // Twenty proposals are already waiting for an answer.
    APPROVAL_LIMIT_REACHED,
    // beFree as a connected app (V51). The server could not be reached at all, so nothing was done.
    BEFREE_UNREACHABLE,
    // beFree answered with an error, timed out, or refused the change it was asked to make.
    BEFREE_REQUEST_FAILED,
    // Notion as a connected app (V52). The server could not be reached at all, so nothing was done.
    NOTION_UNREACHABLE,
    // Notion answered with an error, timed out, or refused the change it was asked to make.
    NOTION_REQUEST_FAILED,
    // An agent connected over MCP (V56). Also the answer for another user's agent.
    MCP_AGENT_NOT_FOUND,
}
