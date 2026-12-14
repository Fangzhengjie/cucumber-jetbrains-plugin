package io.github.fangzhengjie.cucumber.core

/**
 * Web controller endpoints and the request paths that feature steps and step definition code refer
 * to, so the feature steps exercising a controller method can be found from it. Pure text, like the
 * step index:
 * - endpoints: Spring MVC / WebFlux (`@RequestMapping`, `@GetMapping`, ...), JAX-RS (`@Path` with
 *   `@GET`, ...), Micronaut and NestJS (`@Controller` with `@Get`, ...), in Java, Kotlin, Groovy,
 *   Scala and JavaScript / TypeScript; a class-level mapping is the prefix of its methods' paths.
 * - references: paths in string literals of code (`"/users/" + id` and `"/users/%s"` are
 *   `/users/{}`) and in feature step text (`When I GET "/users/42"`), with the HTTP method when it
 *   can be told (`get("/users")`, `POST` in the text).
 *
 * Paths given by constants or built elsewhere (base URL helpers, context paths) are not resolved.
 */
object ControllerEndpoints {

  /**
   * A request mapping in a controller. `methods` is empty when it accepts any HTTP method;
   * `[offset, end)` is its path literal, or the annotation name when the path comes from the class
   * alone.
   */
  data class Endpoint(val methods: Set<String>, val path: String, val offset: Int, val end: Int) {

    private val segments: List<Segment?> by
        lazy(LazyThreadSafetyMode.PUBLICATION) {
          segments(path).filter { it.isNotEmpty() }.map { endpointSegment(it) }
        }

    /** Whether `reference` requests this endpoint (path, and method when both are known). */
    fun matches(reference: PathReference): Boolean {
      if (methods.isNotEmpty() &&
          reference.methods.isNotEmpty() &&
          methods.none { it in reference.methods }) {
        return false
      }
      return matchSegments(segments, 0, segments(reference.path).filter { it.isNotEmpty() }, 0)
    }
  }

  /**
   * A request path found in code or step text. Variable segments are `{}`; `methods` is empty when
   * the HTTP method is unknown.
   */
  data class PathReference(val path: String, val methods: Set<String>)

  private val HTTP_METHODS = setOf("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS")

  private val CLASS_KEYWORD = Regex("""\b(?:class|interface|object|trait|enum|record)\b""")

  private val PATH_TOKEN =
      Regex("""(?<![\w/.:~-])(?:[A-Za-z][\w+.-]*://[^/\s"'`]*)?/[^\s"'`,;()]*""")

  private val UPPER_METHOD = Regex("""\b(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\b""")

  /** `get("/x")`, `.post('/x')`, `getForObject("/x"`, `get().uri("/x"`, Ruby `get '/x'`. */
  private val METHOD_CALL_BEFORE =
      Regex(
          """(?i)\b(get|post|put|delete|patch|head|options)(?:ForObject|ForEntity|ForLocation|Async)?""" +
              """\s*(?:\(\s*\)\s*\.\s*uri\s*\(|\(|\s)\s*$""")

  /** `GET "/x"`, `send a post request to /x`. */
  private val METHOD_WORDS_BEFORE =
      Regex("""(?i)\b(get|post|put|delete|patch|head|options)\b(?:\s+[\w-]+){0,3}\s*["'`]?\s*$""")

  /** Whether endpoints are looked for in files of `language`. */
  @JvmStatic
  fun supports(language: Language): Boolean =
      when (language) {
        Language.JAVA,
        Language.KOTLIN,
        Language.GROOVY,
        Language.SCALA,
        Language.JAVASCRIPT -> true
        else -> false
      }

  // --- endpoints --------------------------------------------------------------

  private class Annotation(
      val name: String,
      val start: Int,
      val nameEnd: Int,
      val argsStart: Int,
      val argsEnd: Int,
      val end: Int,
  ) {
    fun hasArgs(): Boolean = argsStart >= 0
  }

  /** The endpoints declared in `text`, in source order. */
  @JvmStatic
  fun parse(language: Language, text: String): List<Endpoint> {
    if (!supports(language) || text.indexOf('@') < 0) {
      return emptyList()
    }
    val endpoints = ArrayList<Endpoint>()
    var prefix: String? = ""
    for (group in annotationGroups(language, text)) {
      if (isClassDeclaration(language, text, group.last().end)) {
        when (val classPath = classPrefix(language, text, group)) {
          null -> {}
          UNRESOLVED -> prefix = null
          else -> prefix = classPath
        }
      } else {
        val base = prefix ?: continue
        endpoints.addAll(methodEndpoints(language, text, group, base))
      }
    }
    return endpoints
  }

  private fun verb(simpleName: String): String? =
      when (simpleName) {
        "GetMapping",
        "Get",
        "GET" -> "GET"
        "PostMapping",
        "Post",
        "POST" -> "POST"
        "PutMapping",
        "Put",
        "PUT" -> "PUT"
        "DeleteMapping",
        "Delete",
        "DELETE" -> "DELETE"
        "PatchMapping",
        "Patch",
        "PATCH" -> "PATCH"
        "Head",
        "HEAD" -> "HEAD"
        "Options",
        "OPTIONS" -> "OPTIONS"
        else -> null
      }

  /** A class path that is not a literal: the class's endpoints are unknown. */
  private const val UNRESOLVED = "\u0000"

  /** The class-level path prefix, null when the group maps no path, or [UNRESOLVED]. */
  private fun classPrefix(language: Language, text: String, group: List<Annotation>): String? {
    for (annotation in group) {
      val name = annotation.name
      if (name != "RequestMapping" && name != "Path" && name != "Controller") {
        continue
      }
      // Spring's @Controller("name") is a bean name; Micronaut's is "/path", NestJS's any path.
      val beanNameLike = name == "Controller" && language != Language.JAVASCRIPT
      val paths = pathLiterals(language, text, annotation)
      if (paths == null) {
        if (beanNameLike) continue else return UNRESOLVED
      }
      val value = paths.firstOrNull()?.value ?: ""
      if (beanNameLike && !value.startsWith("/")) {
        continue
      }
      return value
    }
    return null
  }

  private fun methodEndpoints(
      language: Language,
      text: String,
      group: List<Annotation>,
      prefix: String,
  ): List<Endpoint> {
    val markers =
        group.filter { it.name == "RequestMapping" || it.name == "All" || verb(it.name) != null }
    if (markers.isEmpty()) {
      return emptyList()
    }
    val methods = LinkedHashSet<String>()
    val paths = ArrayList<Literal>()
    for (annotation in group) {
      verb(annotation.name)?.let { methods.add(it) }
      if (annotation.name == "RequestMapping" && annotation.hasArgs()) {
        for (arg in arguments(language, text, annotation.argsStart, annotation.argsEnd)) {
          if (arg.name == "method") {
            UPPER_METHOD.findAll(text.substring(arg.start, arg.end)).forEach {
              methods.add(it.value)
            }
          }
        }
      }
      if (annotation.name == "Path" || annotation in markers) {
        paths.addAll(pathLiterals(language, text, annotation) ?: return emptyList())
      }
    }
    // Not a path (e.g. MyBatis' @Delete("DELETE FROM ...")); JAX-RS `{id: regex}` may have blanks.
    val usable =
        paths.filter { literal ->
          literal.value.replace(Regex("""\{[^{}]*}"""), "{}").none { it.isWhitespace() }
        }
    if (paths.isNotEmpty() && usable.isEmpty()) {
      return emptyList()
    }
    if (usable.isEmpty()) {
      val marker = markers[0]
      return listOf(Endpoint(methods, join(prefix, ""), marker.start, marker.nameEnd))
    }
    return usable.map { Endpoint(methods, join(prefix, it.value), it.start, it.end) }
  }

  private class Argument(val name: String?, val start: Int, val end: Int)

  /** The top-level arguments in `[from, to)`, with their `name =` / `name:` if any. */
  private fun arguments(language: Language, text: String, from: Int, to: Int): List<Argument> {
    val result = ArrayList<Argument>()
    var depth = 0
    var argStart = from
    var i = from
    val scratch = ArrayList<Literal>()
    fun add(end: Int) {
      val raw = text.substring(argStart, end)
      if (raw.isNotBlank()) {
        val named = Regex("""^\s*(\w+)\s*(?:=|:(?!:))""").find(raw)
        val start = if (named != null) argStart + named.range.last + 1 else argStart
        result.add(Argument(named?.groupValues?.get(1), start, end))
      }
    }
    while (i < to) {
      val skipped = skipAt(language, text, i, to, scratch)
      if (skipped >= 0) {
        i = skipped
        continue
      }
      when (text[i]) {
        '(',
        '[',
        '{' -> depth++
        ')',
        ']',
        '}' -> depth--
        ',' ->
            if (depth == 0) {
              add(i)
              argStart = i + 1
            }
      }
      i++
    }
    add(to)
    return result
  }

  /**
   * The path literals of a mapping annotation (none when it has no path), or null when its path is
   * not given by literals only.
   */
  private fun pathLiterals(
      language: Language,
      text: String,
      annotation: Annotation
  ): List<Literal>? {
    if (!annotation.hasArgs()) {
      return emptyList()
    }
    var positional = 0
    for (arg in arguments(language, text, annotation.argsStart, annotation.argsEnd)) {
      val isPath =
          when (arg.name) {
            null -> positional++ == 0
            "value",
            "path",
            "uri" -> true
            else -> false
          }
      if (!isPath) {
        continue
      }
      val raw = text.substring(arg.start, arg.end).trim()
      if (arg.name == null && language == Language.JAVASCRIPT && raw.startsWith("{")) {
        // NestJS: @Controller({ path: 'users', ... })
        val objectStart = text.indexOf('{', arg.start)
        for (inner in arguments(language, text, objectStart + 1, arg.end)) {
          if (inner.name == "path") {
            return literalsOnly(language, text, inner.start, inner.end)
          }
        }
        return emptyList()
      }
      return literalsOnly(language, text, arg.start, arg.end)
    }
    return emptyList()
  }

  /**
   * The literals in `[from, to)` when nothing but literals and array syntax is there, else null.
   */
  private fun literalsOnly(language: Language, text: String, from: Int, to: Int): List<Literal>? {
    val literals = literals(language, text, from, to)
    val rest = StringBuilder()
    var position = from
    for (literal in literals) {
      rest.append(text, position, literal.start)
      position = literal.end
    }
    rest.append(text, position, to)
    val residue = rest.toString().replace(Regex("""[\s\[\]{}(),]"""), "")
    return if (residue.isEmpty() || residue in setOf("arrayOf", "Array", "listOf", "List")) literals
    else null
  }

  /** Whether the declaration after `from` (the end of its annotations) is a class. */
  private fun isClassDeclaration(language: Language, text: String, from: Int): Boolean {
    val limit = minOf(text.length, from + 400)
    val head = StringBuilder()
    var i = from
    val scratch = ArrayList<Literal>()
    while (i < limit) {
      val skipped = skipAt(language, text, i, limit, scratch)
      if (skipped >= 0) {
        head.append(' ')
        i = skipped
        continue
      }
      val c = text[i]
      if (c == '(' || c == '{' || c == ';' || c == '=') {
        break
      }
      head.append(c)
      i++
    }
    return CLASS_KEYWORD.containsMatchIn(head)
  }

  /**
   * Annotations / decorators outside comments and strings, grouped when only blanks separate them.
   */
  private fun annotationGroups(language: Language, text: String): List<List<Annotation>> {
    val groups = ArrayList<MutableList<Annotation>>()
    var afterAnnotation = false
    val n = text.length
    var i = 0
    val scratch = ArrayList<Literal>()
    while (i < n) {
      val c = text[i]
      if (c.isWhitespace()) {
        i++
        continue
      }
      scratch.clear()
      val skipped = skipAt(language, text, i, n, scratch)
      if (skipped >= 0) {
        if (scratch.isNotEmpty()) {
          afterAnnotation = false
        }
        i = skipped
        continue
      }
      if (c == '@' &&
          i + 1 < n &&
          Character.isJavaIdentifierStart(text[i + 1]) &&
          (i == 0 || !Character.isJavaIdentifierPart(text[i - 1]))) {
        var j = i + 1
        while (j < n && (Character.isJavaIdentifierPart(text[j]) || text[j] == '.')) {
          j++
        }
        val name = text.substring(i + 1, j).substringAfterLast('.')
        var k = j
        while (k < n && (text[k] == ' ' || text[k] == '\t')) {
          k++
        }
        val close = if (k < n && text[k] == '(') closingParen(language, text, k) else -1
        val annotation =
            if (close > 0) Annotation(name, i, j, k + 1, close, close + 1)
            else Annotation(name, i, j, -1, -1, j)
        if (!afterAnnotation) {
          groups.add(ArrayList())
        }
        groups.last().add(annotation)
        afterAnnotation = true
        i = annotation.end
        continue
      }
      afterAnnotation = false
      i++
    }
    return groups
  }

  private fun closingParen(language: Language, text: String, open: Int): Int {
    var depth = 0
    var i = open
    val scratch = ArrayList<Literal>()
    while (i < text.length) {
      val skipped = skipAt(language, text, i, text.length, scratch)
      if (skipped >= 0) {
        i = skipped
        continue
      }
      when (text[i]) {
        '(' -> depth++
        ')' -> if (--depth == 0) return i
      }
      i++
    }
    return -1
  }

  // --- paths ------------------------------------------------------------------

  /** `prefix` and `path` joined into one `/a/b` path. */
  @JvmStatic
  fun join(prefix: String, path: String): String {
    val parts = (segments(prefix) + segments(path)).filter { it.isNotEmpty() }
    return "/" + parts.joinToString("/")
  }

  /** `path` split at `/`, except inside `{...}`. */
  private fun segments(path: String): List<String> {
    val result = ArrayList<String>()
    val current = StringBuilder()
    var depth = 0
    for (c in path) {
      when {
        c == '{' -> depth++
        c == '}' -> depth = maxOf(0, depth - 1)
      }
      if (c == '/' && depth == 0) {
        result.add(current.toString())
        current.setLength(0)
      } else {
        current.append(c)
      }
    }
    result.add(current.toString())
    return result
  }

  /**
   * One endpoint path segment: its regex, and whether it is a whole variable (`{id}`, `:id`, `*`),
   * the only kind a variable reference segment (`"/users/" + id`) matches.
   */
  private class Segment(val regex: Regex, val variable: Boolean)

  /** One endpoint path segment; null for a multi-segment wildcard (`**`, `{*x}`). */
  private fun endpointSegment(segment: String): Segment? {
    if (segment == "**" || (segment.startsWith("{*") && segment.endsWith("}"))) {
      return null
    }
    if (segment.startsWith(":") || segment == "*") {
      return Segment(Regex("[^/]+"), true)
    }
    val whole = segment.startsWith("{") && segment.indexOf('}') == segment.length - 1
    val regex = StringBuilder()
    var i = 0
    while (i < segment.length) {
      val c = segment[i]
      if (c == '{') {
        var depth = 0
        var j = i
        while (j < segment.length) {
          if (segment[j] == '{') depth++
          if (segment[j] == '}' && --depth == 0) break
          j++
        }
        regex.append("[^/]+")
        i = j + 1
        continue
      }
      if (c == '*') {
        regex.append("[^/]*")
      } else if ("\\.[]{}()<>+-=!?^$|".indexOf(c) >= 0) {
        regex.append('\\').append(c)
      } else {
        regex.append(c)
      }
      i++
    }
    return Segment(Regex(regex.toString()), whole)
  }

  private fun isVariable(segment: String): Boolean =
      segment.startsWith(":") || segment == "*" || segment.any { "{}<>%$".indexOf(it) >= 0 }

  private fun matchSegments(
      endpoint: List<Segment?>,
      i: Int,
      reference: List<String>,
      j: Int,
  ): Boolean {
    if (i == endpoint.size) {
      return j == reference.size
    }
    val expected =
        endpoint[i]
            ?: return (j..reference.size).any { matchSegments(endpoint, i + 1, reference, it) }
    if (j == reference.size) {
      return false
    }
    val segment = reference[j]
    val ok = if (isVariable(segment)) expected.variable else expected.regex.matches(segment)
    return ok && matchSegments(endpoint, i + 1, reference, j + 1)
  }

  /**
   * `raw` as a request path (scheme and host, query and fragment dropped, placeholders as `{}`), or
   * null when it is no absolute path or has no literal segment.
   */
  @JvmStatic
  fun reference(raw: String, methods: Set<String> = emptySet()): PathReference? {
    var path =
        raw.replace(Regex("""[#$]\{[^}]*}"""), "{}")
            .replace(Regex("""^[A-Za-z][\w+.-]*://[^/]*"""), "")
    val cut = path.indexOfFirst { it == '?' || it == '#' }
    if (cut >= 0) {
      path = path.substring(0, cut)
    }
    path = path.trimEnd('.', ':', '!')
    if (!path.startsWith("/")) {
      return null
    }
    val parts = segments(path).filter { it.isNotEmpty() }.map { if (isVariable(it)) "{}" else it }
    if (parts.none { !isVariable(it) }) {
      return null
    }
    return PathReference("/" + parts.joinToString("/"), methods)
  }

  /** The request paths in a feature step's text. */
  @JvmStatic
  fun inStepText(stepText: String): List<PathReference> {
    val result = ArrayList<PathReference>()
    for (token in PATH_TOKEN.findAll(stepText)) {
      val before = stepText.substring(0, token.range.first)
      val explicit = METHOD_WORDS_BEFORE.find(before)?.groupValues?.get(1)?.uppercase()
      val methods =
          if (explicit != null) setOf(explicit)
          else UPPER_METHOD.findAll(stepText).mapTo(LinkedHashSet()) { it.value }
      reference(token.value, methods)?.let { result.add(it) }
    }
    return result
  }

  /**
   * The request paths in the string literals of `text[from, to)` (a step definition's source).
   * Literals joined by `+ expression +` become one path with a `{}` segment for the expression.
   */
  @JvmStatic
  fun inCode(
      language: Language,
      text: String,
      from: Int = 0,
      to: Int = text.length,
  ): List<PathReference> {
    val literals = literals(language, text, from, to)
    if (literals.isEmpty()) {
      return emptyList()
    }
    val fallback =
        UPPER_METHOD.findAll(text.substring(from, to)).mapTo(LinkedHashSet()) { it.value }
    val result = ArrayList<PathReference>()
    var i = 0
    while (i < literals.size) {
      val first = literals[i]
      val value = StringBuilder(first.value)
      var last = first
      while (i + 1 < literals.size) {
        val next = literals[i + 1]
        val gap = text.substring(last.end, next.start)
        if (!Regex("""^\s*\+\s*[\w.()\[\]$]+\s*\+\s*$""").matches(gap)) {
          break
        }
        value.append("{}").append(next.value)
        last = next
        i++
      }
      if (Regex("""^\s*\+\s*[\w(]""")
          .containsMatchIn(text.substring(last.end, minOf(to, last.end + 8)))) {
        if (value.endsWith("/")) {
          value.append("{}")
        }
      }
      val before = text.substring(maxOf(from, first.start - 80), first.start)
      val explicit = METHOD_CALL_BEFORE.find(before)?.groupValues?.get(1)?.uppercase()
      val methods = if (explicit != null) setOf(explicit) else fallback
      for (token in PATH_TOKEN.findAll(value)) {
        reference(token.value, methods)?.let { result.add(it) }
      }
      i++
    }
    return result
  }

  // --- source scanning --------------------------------------------------------

  private class Literal(val start: Int, val end: Int, val value: String)

  private fun singleQuoteStrings(language: Language): Boolean =
      when (language) {
        Language.PYTHON,
        Language.RUBY,
        Language.JAVASCRIPT,
        Language.GROOVY -> true
        else -> false
      }

  private fun hashComments(language: Language): Boolean =
      language == Language.PYTHON || language == Language.RUBY

  private fun tripleQuotes(language: Language): Boolean =
      when (language) {
        Language.KOTLIN,
        Language.SCALA,
        Language.GROOVY,
        Language.PYTHON,
        Language.JAVA -> true
        else -> false
      }

  /** The string literals in `[from, to)`, comments skipped. */
  private fun literals(language: Language, text: String, from: Int, to: Int): List<Literal> {
    val result = ArrayList<Literal>()
    var i = from
    while (i < to) {
      val skipped = skipAt(language, text, i, to, result)
      i = if (skipped >= 0) skipped else i + 1
    }
    return result
  }

  /**
   * When a comment, string or character literal starts at `i`, the index after it (a string is
   * added to `out`); else -1.
   */
  private fun skipAt(
      language: Language,
      text: String,
      i: Int,
      to: Int,
      out: MutableList<Literal>,
  ): Int {
    val c = text[i]
    val next = if (i + 1 < to) text[i + 1] else '\u0000'
    if (hashComments(language)) {
      if (c == '#') {
        return lineEnd(text, i, to)
      }
    } else {
      if (c == '/' && next == '/') {
        return lineEnd(text, i, to)
      }
      if (c == '/' && next == '*') {
        val close = text.indexOf("*/", i + 2)
        return if (close < 0 || close + 2 > to) to else close + 2
      }
    }
    val stringQuote = c == '"' || c == '`' || (c == '\'' && singleQuoteStrings(language))
    if (stringQuote) {
      val triple = "$c$c$c"
      if (c != '`' && tripleQuotes(language) && text.startsWith(triple, i)) {
        val close = text.indexOf(triple, i + 3)
        val end = if (close < 0 || close + 3 > to) to else close + 3
        out.add(Literal(i, end, text.substring(i + 3, maxOf(i + 3, end - 3))))
        return end
      }
      val value = StringBuilder()
      var j = i + 1
      while (j < to) {
        val ch = text[j]
        if (ch == '\\' && j + 1 < to) {
          value.append(text[j + 1])
          j += 2
          continue
        }
        if (ch == c || (ch == '\n' && c != '`')) {
          break
        }
        value.append(ch)
        j++
      }
      val end = minOf(j + 1, to)
      out.add(Literal(i, end, value.toString()))
      return end
    }
    if (c == '\'') {
      if (next == '\\') {
        val close = text.indexOf('\'', i + 2)
        return if (close in (i + 2)..minOf(to - 1, i + 9)) close + 1 else -1
      }
      return if (i + 2 < to && text[i + 2] == '\'') i + 3 else -1
    }
    return -1
  }

  private fun lineEnd(text: String, i: Int, to: Int): Int {
    val newline = text.indexOf('\n', i)
    return if (newline < 0 || newline > to) to else newline
  }
}
