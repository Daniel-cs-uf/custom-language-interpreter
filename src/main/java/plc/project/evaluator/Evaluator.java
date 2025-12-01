package plc.project.evaluator;

import plc.project.parser.Ast;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class Evaluator implements Ast.Visitor<RuntimeValue, EvaluateException> {

    private Scope scope;

    public Evaluator(Scope scope) {
        this.scope = scope;
    }

    public Scope getScope() {
        return scope;
    }

    @Override
    public RuntimeValue visit(Ast.Source ast) throws EvaluateException {
        RuntimeValue value = new RuntimeValue.Primitive(null);
        for (var stmt : ast.statements()) {
            try {
                value = visit(stmt);
            } catch (ReturnException e){
                throw new EvaluateException("Return statement outside of function.", Optional.of(ast));
            }
        }
        return value;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Let ast) throws EvaluateException {
        if (scope.resolve(ast.name(), true).isPresent()) {
            throw new EvaluateException(
                    "Variable '" + ast.name() + "' is already defined.",
                    Optional.of(ast)
            );
        }

        RuntimeValue value = ast.value().isPresent()
                ? visit(ast.value().get())
                : new RuntimeValue.Primitive(null);

        scope.define(ast.name(), value);

        return value;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Def ast) throws EvaluateException {
        if (scope.resolve(ast.name(), true).isPresent()) {
            throw new EvaluateException(
                    "Function '" + ast.name() + "' is already defined.",
                    Optional.of(ast)
            );
        }

        // Check for duplicate parameters before creating the function
        var parameterNames = new java.util.HashSet<String>();
        for (String param : ast.parameters()) {
            if (!parameterNames.add(param)) {
                throw new EvaluateException(
                        "Duplicate parameter name: '" + param + "'",
                        Optional.of(ast)
                );
            }
        }

        var definitionScope = this.scope;

        var function = new RuntimeValue.Function(ast.name(), arguments -> {
            if (ast.parameters().size() != arguments.size()) {
                throw new EvaluateException(
                        "Expected " + ast.parameters().size() + " arguments but got " + arguments.size(),
                        Optional.of(ast)
                );
            }

            var original = this.scope;

            try {
                this.scope = new Scope(definitionScope);

                for (int i = 0; i < ast.parameters().size(); i++) {
                    String paramName = ast.parameters().get(i);

                    if (this.scope.resolve(paramName, true).isPresent()) {
                        throw new EvaluateException(
                                "Duplicate parameter name: '" + paramName + "'",
                                Optional.of(ast)
                        );
                    }

                    this.scope.define(paramName, arguments.get(i));
                }

                this.scope = new Scope(this.scope);

                for (var stmt : ast.body()) {
                    visit(stmt);
                }

                return new RuntimeValue.Primitive(null);

            } catch (ReturnException e) {
                return e.getValue();
            } finally {
                this.scope = original;
            }
        });
        scope.define(ast.name(), function);
        return function;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.If ast) throws EvaluateException {
        RuntimeValue conditionValue = visit(ast.condition());

        Boolean condition = requireType(conditionValue, Boolean.class)
                .orElseThrow(() -> new EvaluateException(
                        "Condition must be a Boolean.",
                        Optional.of(ast.condition())
                ));
        var original = this.scope;
        try {
            this.scope = new Scope(original);
            RuntimeValue result = new RuntimeValue.Primitive(null);
            if (condition) {
                for (var stmt : ast.thenBody()) {
                    result = visit(stmt);
                }
            } else {
                for (var stmt : ast.elseBody()) {
                    result = visit(stmt);
                }
            }
            return result;
        } finally {
            this.scope = original;
        }
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.For ast) throws EvaluateException {
        RuntimeValue iterableValue = visit(ast.expression());

        var iterable = requireType(iterableValue, Iterable.class)
                .orElseThrow(() -> new EvaluateException(
                        "For loop expression must be Iterable.",
                        Optional.of(ast.expression())
                ));

        var original = this.scope;

        try {
            for (Object element : iterable) {
                this.scope = new Scope(original);
                RuntimeValue elementValue = (RuntimeValue) element;
                this.scope.define(ast.name(), elementValue);
                this.scope = new Scope(this.scope);
                for (var stmt : ast.body()) {
                    visit(stmt);
                }
            }
        } finally {
            this.scope = original;
        }

        return new RuntimeValue.Primitive(null);
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Return ast) throws EvaluateException {

        RuntimeValue value = ast.value().isPresent()
                ? visit(ast.value().get())
                : new RuntimeValue.Primitive(null);

        throw new ReturnException(value);
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Expression ast) throws EvaluateException {
        return visit(ast.expression());
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Assignment ast) throws EvaluateException {
        if (ast.expression() instanceof Ast.Expr.Variable var) {
            if (scope.resolve(var.name(), false).isEmpty()) {
                throw new EvaluateException(
                        "Variable '" + var.name() + "' is not defined.",
                        Optional.of(ast.expression())
                );
            }

            RuntimeValue value = visit(ast.value());

            scope.assign(var.name(), value);
            return value;

        } else if (ast.expression() instanceof Ast.Expr.Property prop) {
            RuntimeValue receiverValue = visit(prop.receiver());

            var object = requireType(receiverValue, RuntimeValue.ObjectValue.class)
                    .orElseThrow(() -> new EvaluateException(
                            "Property receiver must be an Object.",
                            Optional.of(prop.receiver())
                    ));

            RuntimeValue.ObjectValue current = object;
            boolean found = false;
            while (current != null && !found) {
                if (current.scope().resolve(prop.name(), true).isPresent()) {
                    found = true;
                    break;
                }

                // Move to prototype
                var prototypeValue = current.scope().resolve("prototype", true);
                if (prototypeValue.isPresent()) {
                    var prototype = requireType(prototypeValue.get(), RuntimeValue.ObjectValue.class);
                    current = prototype.orElse(null);
                } else {
                    current = null;
                }
            }

            if (!found) {
                throw new EvaluateException(
                        "Property '" + prop.name() + "' is not defined in object.",
                        Optional.of(ast.expression())
                );
            }

            RuntimeValue value = visit(ast.value());
            object.scope().assign(prop.name(), value);

            return value;

        } else {
            throw new EvaluateException(
                    "Invalid assignment target.",
                    Optional.of(ast.expression())
            );
        }
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Literal ast) throws EvaluateException {
        return new RuntimeValue.Primitive(ast.value());
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Group ast) throws EvaluateException {
        return visit(ast.expression());
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Binary ast) throws EvaluateException {
        switch (ast.operator()) {
            case "+": {
                var left = visit(ast.left());
                var right = visit(ast.right());
                if ((left instanceof RuntimeValue.Primitive lp && lp.value() instanceof String)
                        || (right instanceof RuntimeValue.Primitive rp && rp.value() instanceof String)) {
                    return new RuntimeValue.Primitive(left.print() + right.print());
                }

                var leftInt = requireType(left, BigInteger.class);
                if (leftInt.isPresent()) {
                    var rightInt = requireType(right, BigInteger.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Integer.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftInt.get().add(rightInt));
                }

                var leftDec = requireType(left, BigDecimal.class);
                if (leftDec.isPresent()) {
                    var rightDec = requireType(right, BigDecimal.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Decimal.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftDec.get().add(rightDec));
                }

                throw new EvaluateException(
                        "Left operand must be Integer, Decimal, or String.",
                        Optional.of(ast.left())
                );
            }
            case "-": {
                var left = visit(ast.left());

                var leftInt = requireType(left, BigInteger.class);
                if (leftInt.isPresent()) {
                    var right = visit(ast.right());
                    var rightInt = requireType(right, BigInteger.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Integer.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftInt.get().subtract(rightInt));
                }

                var leftDec = requireType(left, BigDecimal.class);
                if (leftDec.isPresent()) {
                    var right = visit(ast.right());
                    var rightDec = requireType(right, BigDecimal.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Decimal.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftDec.get().subtract(rightDec));
                }

                throw new EvaluateException(
                        "Left operand must be Integer or Decimal.",
                        Optional.of(ast.left())
                );
            }
            case "*": {
                var left = visit(ast.left());

                var leftInt = requireType(left, BigInteger.class);
                if (leftInt.isPresent()) {
                    var right = visit(ast.right());
                    var rightInt = requireType(right, BigInteger.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Integer.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftInt.get().multiply(rightInt));
                }

                var leftDec = requireType(left, BigDecimal.class);
                if (leftDec.isPresent()) {
                    var right = visit(ast.right());
                    var rightDec = requireType(right, BigDecimal.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Decimal.",
                                    Optional.of(ast.right())
                            ));
                    return new RuntimeValue.Primitive(leftDec.get().multiply(rightDec));
                }

                throw new EvaluateException(
                        "Left operand must be Integer or Decimal.",
                        Optional.of(ast.left())
                );
            }
            case "/":{
                var left = visit(ast.left());

                var leftInt = requireType(left, BigInteger.class);
                if (leftInt.isPresent()) {
                    var right = visit(ast.right());
                    var rightInt = requireType(right, BigInteger.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Integer.",
                                    Optional.of(ast.right())
                            ));

                    if (rightInt.equals(BigInteger.ZERO)) {
                        throw new EvaluateException("Division by zero.", Optional.of(ast.right()));
                    }

                    return new RuntimeValue.Primitive(leftInt.get().divide(rightInt));
                }

                var leftDec = requireType(left, BigDecimal.class);
                if (leftDec.isPresent()) {
                    var right = visit(ast.right());
                    var rightDec = requireType(right, BigDecimal.class)
                            .orElseThrow(() -> new EvaluateException(
                                    "Right operand must be Decimal.",
                                    Optional.of(ast.right())
                            ));

                    if (rightDec.compareTo(BigDecimal.ZERO) == 0) {
                        throw new EvaluateException("Division by zero.", Optional.of(ast.right()));
                    }

                    return new RuntimeValue.Primitive(
                            leftDec.get().divide(rightDec, Math.max(leftDec.get().scale(), rightDec.scale()), RoundingMode.HALF_EVEN)
                    );
                }

                throw new EvaluateException(
                        "Left operand must be Integer or Decimal.",
                        Optional.of(ast.left())
                );
            }
            case "==": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                boolean result = Objects.equals(
                        left instanceof RuntimeValue.Primitive lp ? lp.value() : left,
                        right instanceof RuntimeValue.Primitive rp ? rp.value() : right
                );

                return new RuntimeValue.Primitive(result);
            }
            case "!=": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                boolean result = !Objects.equals(
                        left instanceof RuntimeValue.Primitive lp ? lp.value() : left,
                        right instanceof RuntimeValue.Primitive rp ? rp.value() : right
                );

                return new RuntimeValue.Primitive(result);
            }
            case "<": {
                var left = visit(ast.left());

                @SuppressWarnings("unchecked")
                var leftComp = requireType(left, Comparable.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Comparable.",
                                Optional.of(ast.left())
                        ));

                var right = visit(ast.right());

                var rightObj = requireType(right, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be same type as left.",
                                Optional.of(ast.right())
                        ));

                if (leftComp.getClass() != rightObj.getClass()) {
                    throw new EvaluateException(
                            "Operands must be same type.",
                            Optional.of(ast.right())
                    );
                }

                @SuppressWarnings("unchecked")
                boolean result = leftComp.compareTo(rightObj) < 0;
                return new RuntimeValue.Primitive(result);
            }
            case "<=": {
                var left = visit(ast.left());

                @SuppressWarnings("unchecked")
                var leftComp = requireType(left, Comparable.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Comparable.",
                                Optional.of(ast.left())
                        ));

                var right = visit(ast.right());

                var rightObj = requireType(right, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be same type as left.",
                                Optional.of(ast.right())
                        ));

                if (leftComp.getClass() != rightObj.getClass()) {
                    throw new EvaluateException(
                            "Operands must be same type.",
                            Optional.of(ast.right())
                    );
                }

                @SuppressWarnings("unchecked")
                boolean result = leftComp.compareTo(rightObj) <= 0;
                return new RuntimeValue.Primitive(result);
            }
            case ">": {
                var left = visit(ast.left());

                @SuppressWarnings("unchecked")
                var leftComp = requireType(left, Comparable.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Comparable.",
                                Optional.of(ast.left())
                        ));

                var right = visit(ast.right());

                var rightObj = requireType(right, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be same type as left.",
                                Optional.of(ast.right())
                        ));

                if (leftComp.getClass() != rightObj.getClass()) {
                    throw new EvaluateException(
                            "Operands must be same type.",
                            Optional.of(ast.right())
                    );
                }

                @SuppressWarnings("unchecked")
                boolean result = leftComp.compareTo(rightObj) > 0;
                return new RuntimeValue.Primitive(result);
            }
            case ">=": {
                var left = visit(ast.left());

                @SuppressWarnings("unchecked")
                var leftComp = requireType(left, Comparable.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Comparable.",
                                Optional.of(ast.left())
                        ));

                var right = visit(ast.right());

                var rightObj = requireType(right, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be same type as left.",
                                Optional.of(ast.right())
                        ));

                if (leftComp.getClass() != rightObj.getClass()) {
                    throw new EvaluateException(
                            "Operands must be same type.",
                            Optional.of(ast.right())
                    );
                }

                @SuppressWarnings("unchecked")
                boolean result = leftComp.compareTo(rightObj) >= 0;
                return new RuntimeValue.Primitive(result);
            }
            case "AND": {
                var left = visit(ast.left());
                var leftBool = requireType(left, Boolean.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Boolean.",
                                Optional.of(ast.left())
                        ));

                if (!leftBool) {
                    return new RuntimeValue.Primitive(false);
                }

                var right = visit(ast.right());
                var rightBool = requireType(right, Boolean.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be Boolean.",
                                Optional.of(ast.right())
                        ));

                return new RuntimeValue.Primitive(rightBool);
            }
            case "OR": {
                var left = visit(ast.left());
                var leftBool = requireType(left, Boolean.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Left operand must be Boolean.",
                                Optional.of(ast.left())
                        ));

                if (leftBool) {
                    return new RuntimeValue.Primitive(true);
                }

                var right = visit(ast.right());
                var rightBool = requireType(right, Boolean.class)
                        .orElseThrow(() -> new EvaluateException(
                                "Right operand must be Boolean.",
                                Optional.of(ast.right())
                        ));

                return new RuntimeValue.Primitive(rightBool);
            }
            default:
                throw new EvaluateException(
                        "Unknown operator: " + ast.operator(),
                        Optional.of(ast)
                );
        }
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Variable ast) throws EvaluateException {
        return scope.resolve(ast.name(), false)
                .orElseThrow(() -> new EvaluateException(
                        "Variable '" + ast.name() + "' is not defined.",
                        Optional.of(ast)
                ));
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Property ast) throws EvaluateException {
        RuntimeValue receiverValue = visit(ast.receiver());

        var object = requireType(receiverValue, RuntimeValue.ObjectValue.class)
                .orElseThrow(() -> new EvaluateException(
                        "Property receiver must be an Object.",
                        Optional.of(ast.receiver())
                ));

        // Search the entire prototype chain
        RuntimeValue.ObjectValue current = object;
        while (current != null) {
            var result = current.scope().resolve(ast.name(), true);
            if (result.isPresent()) {
                return result.get();
            }

            // Move to prototype
            var prototypeValue = current.scope().resolve("prototype", true);
            if (prototypeValue.isPresent()) {
                var prototype = requireType(prototypeValue.get(), RuntimeValue.ObjectValue.class);
                current = prototype.orElse(null);
            } else {
                current = null;
            }
        }

        throw new EvaluateException(
                "Property '" + ast.name() + "' is not defined in object or its prototypes.",
                Optional.of(ast)
        );
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Function ast) throws EvaluateException {
        var value = scope.resolve(ast.name(), false).orElseThrow(() -> {
            return new EvaluateException("Function " + ast.name() + "is not defined.", Optional.of(ast));
        });
        var function = requireType(value, RuntimeValue.Function.class).orElseThrow(() -> {
            return new EvaluateException("Function " + ast.name() + " is not defined to a RuntimeValue.Function (" + value + ").", Optional.of(ast));
        });

        List<RuntimeValue> evaluatedArgs = new ArrayList<>();
        for (var arg : ast.arguments()) {
            evaluatedArgs.add(visit(arg));
        }

        return function.definition().invoke(evaluatedArgs);
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Method ast) throws EvaluateException {
        RuntimeValue receiverValue = visit(ast.receiver());

        var object = requireType(receiverValue, RuntimeValue.ObjectValue.class)
                .orElseThrow(() -> new EvaluateException(
                        "Method receiver must be an Object.",
                        Optional.of(ast.receiver())
                ));

        var methodValue = object.scope().resolve(ast.name(), false);

        if (methodValue.isEmpty()) {
            var prototypeValue = object.scope().resolve("prototype", true);
            if (prototypeValue.isPresent()) {
                var prototype = requireType(prototypeValue.get(), RuntimeValue.ObjectValue.class);
                if (prototype.isPresent()) {
                    methodValue = prototype.get().scope().resolve(ast.name(), false);
                }
            }
        }

        if (methodValue.isEmpty()) {
            throw new EvaluateException(
                    "Method '" + ast.name() + "' is not defined in object or its prototypes.",
                    Optional.of(ast)
            );
        }

        var function = requireType(methodValue.get(), RuntimeValue.Function.class)
                .orElseThrow(() -> new EvaluateException(
                        "Method '" + ast.name() + "' is not a function.",
                        Optional.of(ast)
                ));

        List<RuntimeValue> evaluatedArgs = new ArrayList<>();

        evaluatedArgs.add(object);

        for (var arg : ast.arguments()) {
            evaluatedArgs.add(visit(arg));
        }

        return function.definition().invoke(evaluatedArgs);
    }

    @Override
    public RuntimeValue visit(Ast.Expr.ObjectExpr ast) throws EvaluateException {
        var outerScope = this.scope;

        RuntimeValue.ObjectValue object = new RuntimeValue.ObjectValue(
                ast.name(),
                new Scope(outerScope)
        );

        var original = this.scope;

        try {
            this.scope = object.scope();

            for (var letStmt : ast.fields()) {
                if (this.scope.resolve(letStmt.name(), true).isPresent()) {
                    throw new EvaluateException(
                            "Field '" + letStmt.name() + "' is already defined in object.",
                            Optional.of(letStmt)
                    );
                }

                RuntimeValue value = letStmt.value().isPresent()
                        ? visit(letStmt.value().get())
                        : new RuntimeValue.Primitive(null);

                this.scope.define(letStmt.name(), value);
            }

            for (var defStmt : ast.methods()) {
                if (this.scope.resolve(defStmt.name(), true).isPresent()) {
                    throw new EvaluateException(
                            "Method '" + defStmt.name() + "' is already defined in object.",
                            Optional.of(defStmt)
                    );
                }

                if (defStmt.parameters().contains("this")) {
                    throw new EvaluateException(
                            "'this' cannot be used as a parameter name.",
                            Optional.of(defStmt)
                    );
                }

                var parameterNames = new java.util.HashSet<String>();
                for (String param : defStmt.parameters()) {
                    if (!parameterNames.add(param)) {
                        throw new EvaluateException(
                                "Duplicate parameter name: '" + param + "'",
                                Optional.of(defStmt)
                        );
                    }
                }

                // Create method function
                var method = new RuntimeValue.Function(defStmt.name(), arguments -> {
                    if (arguments.size() != defStmt.parameters().size() + 1) {
                        throw new EvaluateException(
                                "Expected " + (defStmt.parameters().size() + 1) +
                                        " arguments (including 'this') but got " + arguments.size(),
                                Optional.of(defStmt)
                        );
                    }

                    var methodOriginal = this.scope;

                    try {
                        this.scope = new Scope(outerScope);

                        this.scope.define("this", arguments.get(0));

                        for (int i = 0; i < defStmt.parameters().size(); i++) {
                            String paramName = defStmt.parameters().get(i);

                            if (this.scope.resolve(paramName, true).isPresent()) {
                                throw new EvaluateException(
                                        "Duplicate parameter name: '" + paramName + "'",
                                        Optional.of(defStmt)
                                );
                            }

                            this.scope.define(paramName, arguments.get(i + 1));
                        }

                        this.scope = new Scope(this.scope);

                        for (var bodyStmt : defStmt.body()) {
                            visit(bodyStmt);
                        }
                        return new RuntimeValue.Primitive(null);

                    } catch (ReturnException e) {
                        return e.getValue();
                    } finally {
                        this.scope = methodOriginal;
                    }
                });
                this.scope.define(defStmt.name(), method);
            }

        } finally {
            this.scope = original;
        }
        return object;
    }

    /**
     * Helper function for extracting RuntimeValues of specific types. If type
     * is a subclass of {@link RuntimeValue} the check applies to the value
     * itself, otherwise the value must be a {@link RuntimeValue.Primitive} and
     * the check applies to the primitive value.
     */
    private static <T> Optional<T> requireType(RuntimeValue value, Class<T> type) {
        //To be discussed in lecture
        Optional<Object> unwrapped = RuntimeValue.class.isAssignableFrom(type)
                ? Optional.of(value)
                : requireType(value, RuntimeValue.Primitive.class).map(RuntimeValue.Primitive::value);
        return (Optional<T>) unwrapped.filter(type::isInstance); //cast checked by isInstance
    }

    private static class ReturnException extends RuntimeException {
        private final RuntimeValue value;
        public ReturnException(RuntimeValue value) {
            super(null, null, false, false);
            this.value = value;
        }
        public RuntimeValue getValue() {
            return value;
        }
    }

}
