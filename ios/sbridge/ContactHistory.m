#import "ContactHistory.h"

@implementation EZContactHistory

+ (instancetype)readStore:(CNContactStore *)store since:(NSData *)token excludingAuthor:(NSString *)author {
    CNChangeHistoryFetchRequest *request = [CNChangeHistoryFetchRequest new];
    request.startingToken = token;
    request.shouldUnifyResults = NO;
    request.includeGroupChanges = YES;
    request.excludedTransactionAuthors = @[author];

    // Contacts exposes this change-history enumerator to Objective-C.
    CNFetchResult<NSEnumerator<CNChangeHistoryEvent *> *> *result =
        [store enumeratorForChangeHistoryFetchRequest:request error:NULL];
    if (!result) return nil;
    NSMutableSet<NSString *> *changed = [NSMutableSet set];
    for (CNChangeHistoryEvent *event in result.value) {
        NSString *identifier = nil;
        if ([event isKindOfClass:CNChangeHistoryDropEverythingEvent.class]) return nil;
        if ([event isKindOfClass:CNChangeHistoryAddContactEvent.class]) {
            identifier = ((CNChangeHistoryAddContactEvent *)event).contact.identifier;
        } else if ([event isKindOfClass:CNChangeHistoryUpdateContactEvent.class]) {
            identifier = ((CNChangeHistoryUpdateContactEvent *)event).contact.identifier;
        } else if ([event isKindOfClass:CNChangeHistoryDeleteContactEvent.class]) {
            identifier = ((CNChangeHistoryDeleteContactEvent *)event).contactIdentifier;
        } else if ([event isKindOfClass:CNChangeHistoryAddMemberToGroupEvent.class]) {
            identifier = ((CNChangeHistoryAddMemberToGroupEvent *)event).member.identifier;
        } else if ([event isKindOfClass:CNChangeHistoryRemoveMemberFromGroupEvent.class]) {
            identifier = ((CNChangeHistoryRemoveMemberFromGroupEvent *)event).member.identifier;
        }
        if (identifier) [changed addObject:identifier];
    }
    EZContactHistory *history = [EZContactHistory new];
    history->_token = result.currentHistoryToken;
    history->_changedIdentifiers = [changed copy];
    return history;
}

@end
