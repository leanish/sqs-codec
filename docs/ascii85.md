# ASCII85

ASCII85 is an experimental way to carry bytes as text. It writes four bytes as five characters, where Base64 writes three as four, so it's somewhat smaller for full groups; some short bodies tie with unpadded Base64.

**It's meant for sqs-codec on both ends, not for other ASCII85 tools.** ASCII85 has several dialects, so this one is small and strict, and the format stays stable between producers and consumers:

| | What sqs-codec does |
| --- | --- |
| Adobe's markers, `<~` and `~>` | Never writes them, refuses them |
| Whitespace | Never writes it, refuses it |
| The shorthands `z` and `y` | Never writes them, refuses them |
| A character outside `!` to `u`, a lone last character, or a group that decodes to more than 32 bits, a partial one included | Refuses it |
| A final partial group | Writes the standard form. On decoding, it pads the group with `u`, so it also accepts other spellings of the same bytes: `!"` for the byte `00`, whose standard form is `!!` |

**Why its own code and not a library:** the dialect is small, libraries differ in what they accept, and with the code here the tests fix what this one accepts and refuses.

Reading other dialects would change the wire format, so it needs a deliberate compatibility decision, not a more tolerant parser.
