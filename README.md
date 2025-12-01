# Custom Language Interpreter

A complete front-to-back implementation of a small programming language in Java,
built stage by stage: source text is **lexed** into tokens, **parsed** into an
abstract syntax tree, **type-checked**, and then either **evaluated** directly or
**compiled** to Java source.

## Pipeline

```
source ──▶ Lexer ──▶ Parser ──▶ Analyzer ──▶ ┬─▶ Evaluator (interpret)
          tokens     AST        typed IR     └─▶ Generator (emit Java)
```

| Stage | Package | Responsibility |
|-------|---------|----------------|
| **Lexer** | [`lexer`](src/main/java/plc/project/lexer) | Converts raw characters into a stream of tokens (identifiers, literals, operators), reporting `LexException`s on invalid input. |
| **Parser** | [`parser`](src/main/java/plc/project/parser) | Recursive-descent parser that turns tokens into an `Ast`, raising `ParseException` on malformed programs. |
| **Analyzer** | [`analyzer`](src/main/java/plc/project/analyzer) | Performs semantic analysis / type checking, building a typed intermediate representation (`Ir`) with scopes and environments. |
| **Evaluator** | [`evaluator`](src/main/java/plc/project/evaluator) | Tree-walking interpreter that executes the program and produces runtime values. |
| **Generator** | [`generator`](src/main/java/plc/project/generator) | Code generator that emits equivalent Java source from the analyzed program. |

Each stage has its own exception type and scope/environment handling, and the
whole pipeline is exercised by an extensive JUnit 5 test suite under
[`src/test`](src/test/java/plc/project).

## Building & testing

This is a Gradle project (Java 24, JUnit 5):

```bash
./gradlew build      # compile everything
./gradlew test       # run the lexer/parser/analyzer/evaluator/generator tests
```

`Main` wires the stages together; `DebugTest` is a small scratch entry point for
trying the pipeline on ad-hoc input.
