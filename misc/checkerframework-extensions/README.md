# Log values checker

Build with `-Pcheckerframework` to check formatted JBoss Logger calls.
The `-AlogValuesClasses` processor option selects a comma-separated list of fully qualified classes.
When the option is absent, the checker checks every class in the module.
Dynamic `String` and `CharSequence` arguments must be passed directly through `LogValues.quote()`.
String literals, null, and values of other types are allowed.

The checker examines resolved calls and types during compilation.
It does not trace values through variables or infer whether a value originates from a request.
The Maven profile selects `ClientManager` for the first migration and can expand the list as other classes are migrated.
