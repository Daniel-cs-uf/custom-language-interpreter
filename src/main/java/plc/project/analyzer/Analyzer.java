package plc.project.analyzer;

import plc.project.parser.Ast;
import plc.project.parser.Parser;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;

public final class Analyzer implements Ast.Visitor<Ir, AnalyzeException> {

    private Scope scope;

    public Analyzer(Scope scope) {
        this.scope = scope;
    }

    public Scope getScope() {
        return scope;
    }

    @Override
    public Ir.Source visit(Ast.Source ast) throws AnalyzeException {
        var statements = new ArrayList<Ir.Stmt>();
        for (var statement : ast.statements()) {
            statements.add(visit(statement));
        }
        return new Ir.Source(statements);
    }

    private Ir.Stmt visit(Ast.Stmt ast) throws AnalyzeException {
        return (Ir.Stmt) visit((Ast) ast);
    }

    @Override
    public Ir.Stmt.Let visit(Ast.Stmt.Let ast) throws AnalyzeException {
        Type varType;
        if (ast.type().isPresent()) {
            String typeName = ast.type().get();
            varType = Environment.TYPES.get(typeName);
            if (varType == null) {
                throw new AnalyzeException(
                        "Unknown type '" + typeName + "'.",
                        Optional.of(ast)
                );
            }
        } else if (ast.value().isPresent()) {
            var valueExpr = visit(ast.value().get());
            varType = valueExpr.type();
        } else {
            varType = Type.DYNAMIC;
        }

        Optional<Ir.Expr> value = Optional.empty();
        if (ast.value().isPresent()) {
            var valueExpr = visit(ast.value().get());

            if (!valueExpr.type().isSubtypeOf(varType)) {
                throw new AnalyzeException(
                        "Cannot assign " + valueExpr.type() + " to variable of type " + varType + ".",
                        Optional.of(ast.value().get())
                );
            }

            value = Optional.of(valueExpr);
        }

        if (scope.resolve(ast.name(), true).isPresent()) {
            throw new AnalyzeException(
                    "Variable '" + ast.name() + "' is already defined.",
                    Optional.of(ast)
            );
        }
        scope.define(ast.name(), varType);
        return new Ir.Stmt.Let(ast.name(), varType, value);
    }

    @Override
    public Ir.Stmt.Def visit(Ast.Stmt.Def ast) throws AnalyzeException {
        var parameterTypes = new ArrayList<Type>();
        for (int i = 0; i < ast.parameters().size(); i++) {
            if (i < ast.parameterTypes().size() && ast.parameterTypes().get(i).isPresent()) {
                String typeName = ast.parameterTypes().get(i).get();
                Type paramType = Environment.TYPES.get(typeName);

                if (paramType == null) {
                    throw new AnalyzeException(
                            "Unknown type '" + typeName + "'.",
                            Optional.of(ast)
                    );
                }
                parameterTypes.add(paramType);
            } else {
                parameterTypes.add(Type.DYNAMIC);
            }
        }

        Type returnType;
        if (ast.returnType().isPresent()) {
            String typeName = ast.returnType().get();
            returnType = Environment.TYPES.get(typeName);

            if (returnType == null) {
                throw new AnalyzeException(
                        "Unknown type '" + typeName + "'.",
                        Optional.of(ast)
                );
            }
        } else {
            returnType = Type.DYNAMIC;
        }
        if (scope.resolve(ast.name(), true).isPresent()) {
            throw new AnalyzeException(
                    "Function '" + ast.name() + "' is already defined.",
                    Optional.of(ast)
            );
        }

        Type functionType = new Type.Function(parameterTypes, returnType);
        scope.define(ast.name(), functionType);

        var original = this.scope;
        try {
            this.scope = new Scope(original);

            this.scope.define("$RETURN", returnType);

            var parameters = new ArrayList<Ir.Stmt.Def.Parameter>();
            for (int i = 0; i < ast.parameters().size(); i++) {
                String paramName = ast.parameters().get(i);
                Type paramType = parameterTypes.get(i);

                if (this.scope.resolve(paramName, true).isPresent()) {
                    throw new AnalyzeException(
                            "Duplicate parameter '" + paramName + "'.",
                            Optional.of(ast)
                    );
                }

                this.scope.define(paramName, paramType);
                parameters.add(new Ir.Stmt.Def.Parameter(paramName, paramType));
            }

            var body = new ArrayList<Ir.Stmt>();
            for (var stmt : ast.body()) {
                body.add(visit(stmt));
            }
            return new Ir.Stmt.Def(ast.name(), parameters, returnType, body);
        } finally {
            this.scope = original;
        }
    }

    @Override
    public Ir.Stmt.If visit(Ast.Stmt.If ast) throws AnalyzeException {
        var condition = visit(ast.condition());
        if (!condition.type().equals(Type.BOOLEAN)) {
            throw new AnalyzeException(
                    "Condition must be Boolean, got " + condition.type() + ".",
                    Optional.of(ast.condition())
            );
        }

        var original = this.scope;
        try {
            this.scope = new Scope(original);

            var thenBody = new ArrayList<Ir.Stmt>();
            for (var stmt : ast.thenBody()) {
                thenBody.add(visit(stmt));
            }
            this.scope = new Scope(original);

            var elseBody = new ArrayList<Ir.Stmt>();
            for (var stmt : ast.elseBody()) {
                elseBody.add(visit(stmt));
            }

            return new Ir.Stmt.If(condition, thenBody, elseBody);

        } finally {
            this.scope = original;
        }
    }

    @Override
    public Ir.Stmt.For visit(Ast.Stmt.For ast) throws AnalyzeException {
        var expression = visit(ast.expression());


        if (!expression.type().isSubtypeOf(Type.ITERABLE)) {
            throw new AnalyzeException(
                    "Expression must be Iterable, got " + expression.type() + ".",
                    Optional.of(ast.expression())
            );
        }
        var original = this.scope;
        try {
            this.scope = new Scope(original);
            this.scope.define(ast.name(), Type.INTEGER);
            this.scope = new Scope(this.scope);
            var body = new ArrayList<Ir.Stmt>();
            for (var stmt : ast.body()) {
                body.add(visit(stmt));
            }
            return new Ir.Stmt.For(ast.name(), Type.INTEGER, expression, body);
        } finally {
            this.scope = original;
        }
    }

    @Override
    public Ir.Stmt.Return visit(Ast.Stmt.Return ast) throws AnalyzeException {
        Type returnType = scope.resolve("$RETURN", false).orElseThrow(() ->
                new AnalyzeException(
                        "Return statement outside of function.",
                        Optional.of(ast)
                )
        );

        Optional<Ir.Expr> value = Optional.empty();
        Type valueType = Type.NIL;

        if (ast.value().isPresent()) {
            var valueExpr = visit(ast.value().get());
            valueType = valueExpr.type();
            value = Optional.of(valueExpr);
        }
        if (!valueType.isSubtypeOf(returnType)) {
            throw new AnalyzeException(
                    "Return value must be " + returnType + ", got " + valueType + ".",
                    ast.value().isPresent() ? Optional.of(ast.value().get()) : Optional.of(ast)
            );
        }
        return new Ir.Stmt.Return(value);
    }

    @Override
    public Ir.Stmt.Expression visit(Ast.Stmt.Expression ast) throws AnalyzeException {
        var expression = visit(ast.expression());
        return new Ir.Stmt.Expression(expression);
    }

    @Override
    public Ir.Stmt.Assignment visit(Ast.Stmt.Assignment ast) throws AnalyzeException {
        var value = visit(ast.value());
        if (ast.expression() instanceof Ast.Expr.Variable var) {
            Type varType = scope.resolve(var.name(), false)
                    .orElseThrow(() -> new AnalyzeException(
                            "Variable '" + var.name() + "' is not defined.",
                            Optional.of(ast.expression())
                    ));
            if (!value.type().isSubtypeOf(varType)) {
                throw new AnalyzeException(
                        "Cannot assign " + value.type() + " to variable of type " + varType + ".",
                        Optional.of(ast.value())
                );
            }
            var variable = visit(ast.expression());
            return new Ir.Stmt.Assignment.Variable(
                    (Ir.Expr.Variable) variable,
                    value
            );
        } else if (ast.expression() instanceof Ast.Expr.Property propAst) {
            var receiverExpr = visit(propAst.receiver());
            if (receiverExpr.type() instanceof Type.ObjectType objectType) {
                var propertyType = objectType.scope().resolve(propAst.name(), false);
                if (propertyType.isEmpty()) {
                    // BONUS: Check prototype chain
                    var prototypeType = objectType.scope().resolve("prototype", false);
                    if (prototypeType.isPresent() && prototypeType.get() instanceof Type.ObjectType prototypeObj) {
                        propertyType = prototypeObj.scope().resolve(propAst.name(), false);
                    }
                }
                if (propertyType.isEmpty()) {
                    throw new AnalyzeException(
                            "Property '" + propAst.name() + "' is not defined on object.",
                            Optional.of(ast.expression())
                    );
                }
                if (!value.type().isSubtypeOf(propertyType.get())) {
                    throw new AnalyzeException(
                            "Cannot assign " + value.type() + " to property of type " + propertyType.get() + ".",
                            Optional.of(ast.value())
                    );
                }
                var property = (Ir.Expr.Property) visit(ast.expression());
                return new Ir.Stmt.Assignment.Property(property, value);
            } else if (receiverExpr.type().equals(Type.DYNAMIC)) {
                var property = (Ir.Expr.Property) visit(ast.expression());
                return new Ir.Stmt.Assignment.Property(property, value);
            } else {
                throw new AnalyzeException(
                        "Receiver must be an object or Dynamic, got " + receiverExpr.type() + ".",
                        Optional.of(ast.expression())
                );
            }
        } else {
            throw new AnalyzeException(
                    "Invalid assignment target.",
                    Optional.of(ast.expression())
            );
        }
    }

    private Ir.Expr visit(Ast.Expr ast) throws AnalyzeException {
        return (Ir.Expr) visit((Ast) ast); //helper to cast visit(Ast.Expr) to Ir.Expr
    }

    @Override
    public Ir.Expr.Literal visit(Ast.Expr.Literal ast) throws AnalyzeException {
        var type = switch (ast.value()) {
            case null -> Type.NIL;
            case Boolean _ -> Type.BOOLEAN;
            case BigInteger _ -> Type.INTEGER;
            case BigDecimal _ -> Type.DECIMAL;
            case Character _ -> Type.CHARACTER;
            case String _ -> Type.STRING;
            default -> throw new AssertionError(ast.value().getClass());
        };
        return new Ir.Expr.Literal(ast.value(), type);
    }

    @Override
    public Ir.Expr.Group visit(Ast.Expr.Group ast) throws AnalyzeException {
        var expression = visit(ast.expression());
        return new Ir.Expr.Group(expression);
    }

    @Override
    public Ir.Expr.Binary visit(Ast.Expr.Binary ast) throws AnalyzeException {
        switch (ast.operator()) {
            case "+": {
                var left = visit(ast.left());
                var right = visit(ast.right());
                if (left.type().equals(Type.STRING) || right.type().equals(Type.STRING)) {
                    return new Ir.Expr.Binary("+", left, right, Type.STRING);
                }

                if (left.type().equals(Type.INTEGER) && right.type().equals(Type.INTEGER)) {
                    return new Ir.Expr.Binary("+", left, right, Type.INTEGER);
                }

                if (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DECIMAL)) {
                    return new Ir.Expr.Binary("+", left, right, Type.DECIMAL);
                }

                if (left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DYNAMIC)) {
                    return new Ir.Expr.Binary("+", left, right, Type.DYNAMIC);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.STRING))
                        || (left.type().equals(Type.STRING) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary("+", left, right, Type.STRING);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.INTEGER))
                        || (left.type().equals(Type.INTEGER) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary("+", left, right, Type.INTEGER);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DECIMAL))
                        || (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary("+", left, right, Type.DECIMAL);
                }

                throw new AnalyzeException(
                        "Operator '+' cannot be applied to " + left.type() + " and " + right.type() + ".",
                        Optional.of(ast)
                );
            }

            case "-":
            case "*": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                if (left.type().equals(Type.INTEGER) && right.type().equals(Type.INTEGER)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.INTEGER);
                }

                if (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DECIMAL)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.DECIMAL);
                }

                if (left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DYNAMIC)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.DYNAMIC);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.INTEGER))
                        || (left.type().equals(Type.INTEGER) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.INTEGER);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DECIMAL))
                        || (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.DECIMAL);
                }

                throw new AnalyzeException(
                        "Operator '" + ast.operator() + "' cannot be applied to " + left.type() + " and " + right.type() + ".",
                        Optional.of(ast)
                );
            }

            case "/": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                if (left.type().equals(Type.INTEGER) && right.type().equals(Type.INTEGER)) {
                    return new Ir.Expr.Binary("/", left, right, Type.INTEGER);
                }

                if (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DECIMAL)) {
                    return new Ir.Expr.Binary("/", left, right, Type.DECIMAL);
                }

                if (left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DYNAMIC)) {
                    return new Ir.Expr.Binary("/", left, right, Type.DYNAMIC);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.INTEGER))
                        || (left.type().equals(Type.INTEGER) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary("/", left, right, Type.INTEGER);
                }

                if ((left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DECIMAL))
                        || (left.type().equals(Type.DECIMAL) && right.type().equals(Type.DYNAMIC))) {
                    return new Ir.Expr.Binary("/", left, right, Type.DECIMAL);
                }

                throw new AnalyzeException(
                        "Operator '/' cannot be applied to " + left.type() + " and " + right.type() + ".",
                        Optional.of(ast)
                );
            }

            case "==":
            case "!=": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                if (left.type().isSubtypeOf(right.type()) || right.type().isSubtypeOf(left.type())) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
                }

                throw new AnalyzeException(
                        "Operator '" + ast.operator() + "' cannot be applied to " + left.type() + " and " + right.type() + ".",
                        Optional.of(ast)
                );
            }

            case "<":
            case "<=":
            case ">":
            case ">=": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                if (left.type().isSubtypeOf(Type.COMPARABLE)
                        && right.type().equals(left.type())) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
                }

                if (left.type().equals(Type.DYNAMIC) && right.type().isSubtypeOf(Type.COMPARABLE)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
                }
                if (right.type().equals(Type.DYNAMIC) && left.type().isSubtypeOf(Type.COMPARABLE)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
                }
                if (left.type().equals(Type.DYNAMIC) && right.type().equals(Type.DYNAMIC)) {
                    return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
                }

                throw new AnalyzeException(
                        "Operator '" + ast.operator() + "' cannot be applied to " + left.type() + " and " + right.type() + ".",
                        Optional.of(ast)
                );
            }

            case "AND":
            case "OR": {
                var left = visit(ast.left());
                var right = visit(ast.right());

                if (!left.type().equals(Type.BOOLEAN) && !left.type().equals(Type.DYNAMIC)) {
                    throw new AnalyzeException(
                            "Left operand must be Boolean, got " + left.type() + ".",
                            Optional.of(ast.left())
                    );
                }

                if (!right.type().equals(Type.BOOLEAN) && !right.type().equals(Type.DYNAMIC)) {
                    throw new AnalyzeException(
                            "Right operand must be Boolean, got " + right.type() + ".",
                            Optional.of(ast.right())
                    );
                }

                return new Ir.Expr.Binary(ast.operator(), left, right, Type.BOOLEAN);
            }

            default:
                throw new AnalyzeException(
                        "Unknown operator: " + ast.operator(),
                        Optional.of(ast)
                );
        }
    }

    @Override
    public Ir.Expr.Variable visit(Ast.Expr.Variable ast) throws AnalyzeException {
        Type type = scope.resolve(ast.name(), false)
                .orElseThrow(() -> new AnalyzeException(
                        "Variable '" + ast.name() + "' is not defined.",
                        Optional.of(ast)
                ));

        return new Ir.Expr.Variable(ast.name(), type);
    }

    @Override
    public Ir.Expr.Property visit(Ast.Expr.Property ast) throws AnalyzeException {
        var receiver = visit(ast.receiver());
        if (receiver.type() instanceof Type.ObjectType objectType) {
            var propertyType = objectType.scope().resolve(ast.name(), false);
            if (propertyType.isPresent()) {
                return new Ir.Expr.Property(receiver, ast.name(), propertyType.get());
            }
            var prototypeType = objectType.scope().resolve("prototype", false);
            if (prototypeType.isPresent() && prototypeType.get() instanceof Type.ObjectType prototypeObj) {
                propertyType = prototypeObj.scope().resolve(ast.name(), false);
                if (propertyType.isPresent()) {
                    return new Ir.Expr.Property(receiver, ast.name(), propertyType.get());
                }
            }
            throw new AnalyzeException(
                    "Property '" + ast.name() + "' is not defined on object.",
                    Optional.of(ast)
            );
        } else if (receiver.type().equals(Type.DYNAMIC)) {
            return new Ir.Expr.Property(receiver, ast.name(), Type.DYNAMIC);
        } else {
            throw new AnalyzeException(
                    "Receiver must be an object or Dynamic, got " + receiver.type() + ".",
                    Optional.of(ast.receiver())
            );
        }
    }

    @Override
    public Ir.Expr.Function visit(Ast.Expr.Function ast) throws AnalyzeException {
        Type funcType = scope.resolve(ast.name(), false)
                .orElseThrow(() -> new AnalyzeException(
                        "Function '" + ast.name() + "' is not defined.",
                        Optional.of(ast)
                ));
        if (!(funcType instanceof Type.Function function)) {
            throw new AnalyzeException(
                    "'" + ast.name() + "' is not a function, got " + funcType + ".",
                    Optional.of(ast)
            );
        }
        if (ast.arguments().size() != function.parameters().size()) {
            throw new AnalyzeException(
                    "Expected " + function.parameters().size() + " arguments, got " + ast.arguments().size() + ".",
                    Optional.of(ast)
            );
        }
        var arguments = new ArrayList<Ir.Expr>();
        for (int i = 0; i < ast.arguments().size(); i++) {
            var arg = visit(ast.arguments().get(i));
            Type paramType = function.parameters().get(i);
            if (!arg.type().isSubtypeOf(paramType)) {
                throw new AnalyzeException(
                        "Argument " + i + " must be " + paramType + ", got " + arg.type() + ".",
                        Optional.of(ast.arguments().get(i))
                );
            }

            arguments.add(arg);
        }

        return new Ir.Expr.Function(ast.name(), arguments, function.returns());
    }

    @Override
    public Ir.Expr.Method visit(Ast.Expr.Method ast) throws AnalyzeException {
        var receiver = visit(ast.receiver());
        if (receiver.type() instanceof Type.ObjectType objectType) {
            var methodType = objectType.scope().resolve(ast.name(), false);
            if (methodType.isEmpty()) {
                var prototypeType = objectType.scope().resolve("prototype", false);
                if (prototypeType.isPresent() && prototypeType.get() instanceof Type.ObjectType prototypeObj) {
                    methodType = prototypeObj.scope().resolve(ast.name(), false);
                }
            }
            if (methodType.isEmpty()) {
                throw new AnalyzeException(
                        "Method '" + ast.name() + "' is not defined on object.",
                        Optional.of(ast)
                );
            }
            if (!(methodType.get() instanceof Type.Function function)) {
                throw new AnalyzeException(
                        "'" + ast.name() + "' is not a method, got " + methodType.get() + ".",
                        Optional.of(ast)
                );
            }
            if (ast.arguments().size() != function.parameters().size()) {
                throw new AnalyzeException(
                        "Expected " + function.parameters().size() + " arguments, got " + ast.arguments().size() + ".",
                        Optional.of(ast)
                );
            }
            var arguments = new ArrayList<Ir.Expr>();
            for (int i = 0; i < ast.arguments().size(); i++) {
                var arg = visit(ast.arguments().get(i));
                Type paramType = function.parameters().get(i);

                if (!arg.type().isSubtypeOf(paramType)) {
                    throw new AnalyzeException(
                            "Argument " + i + " must be " + paramType + ", got " + arg.type() + ".",
                            Optional.of(ast.arguments().get(i))
                    );
                }
                arguments.add(arg);
            }
            return new Ir.Expr.Method(receiver, ast.name(), arguments, function.returns());
        } else if (receiver.type().equals(Type.DYNAMIC)) {
            var arguments = new ArrayList<Ir.Expr>();
            for (var arg : ast.arguments()) {
                arguments.add(visit(arg));
            }

            return new Ir.Expr.Method(receiver, ast.name(), arguments, Type.DYNAMIC);

        } else {
            throw new AnalyzeException(
                    "Receiver must be an object or Dynamic, got " + receiver.type() + ".",
                    Optional.of(ast.receiver())
            );
        }
    }

    @Override
    public Ir.Expr.ObjectExpr visit(Ast.Expr.ObjectExpr ast) throws AnalyzeException {
        var objectScope = new Scope(null);
        Type objectType = new Type.ObjectType(ast.name(), objectScope);
        var original = this.scope;

        try {
            this.scope = objectScope;
            var fields = new ArrayList<Ir.Stmt.Let>();
            for (var field : ast.fields()) {
                Type fieldType;
                if (field.type().isPresent()) {
                    String typeName = field.type().get();
                    fieldType = Environment.TYPES.get(typeName);

                    if (fieldType == null) {
                        throw new AnalyzeException(
                                "Unknown type '" + typeName + "'.",
                                Optional.of(field)
                        );
                    }
                } else if (field.value().isPresent()) {
                    var valueExpr = visit(field.value().get());
                    fieldType = valueExpr.type();
                } else {
                    fieldType = Type.DYNAMIC;
                }

                Optional<Ir.Expr> value = Optional.empty();
                if (field.value().isPresent()) {
                    var valueExpr = visit(field.value().get());
                    if (!valueExpr.type().isSubtypeOf(fieldType)) {
                        throw new AnalyzeException(
                                "Cannot assign " + valueExpr.type() + " to field of type " + fieldType + ".",
                                Optional.of(field.value().get())
                        );
                    }
                    value = Optional.of(valueExpr);
                }
                if (objectScope.resolve(field.name(), true).isPresent()) {
                    throw new AnalyzeException(
                            "Field '" + field.name() + "' is already defined.",
                            Optional.of(field)
                    );
                }

                objectScope.define(field.name(), fieldType);
                fields.add(new Ir.Stmt.Let(field.name(), fieldType, value));
            }
            var methods = new ArrayList<Ir.Stmt.Def>();
            for (var method : ast.methods()) {
                var parameterTypes = new ArrayList<Type>();
                for (int i = 0; i < method.parameters().size(); i++) {
                    if (i < method.parameterTypes().size() && method.parameterTypes().get(i).isPresent()) {
                        String typeName = method.parameterTypes().get(i).get();
                        Type paramType = Environment.TYPES.get(typeName);

                        if (paramType == null) {
                            throw new AnalyzeException(
                                    "Unknown type '" + typeName + "'.",
                                    Optional.of(method)
                            );
                        }
                        parameterTypes.add(paramType);
                    } else {
                        parameterTypes.add(Type.DYNAMIC);
                    }
                }

                Type returnType;
                if (method.returnType().isPresent()) {
                    String typeName = method.returnType().get();
                    returnType = Environment.TYPES.get(typeName);
                    if (returnType == null) {
                        throw new AnalyzeException(
                                "Unknown type '" + typeName + "'.",
                                Optional.of(method)
                        );
                    }
                } else {
                    returnType = Type.DYNAMIC;
                }
                if (objectScope.resolve(method.name(), true).isPresent()) {
                    throw new AnalyzeException(
                            "Method '" + method.name() + "' is already defined.",
                            Optional.of(method)
                    );
                }


                Type methodType = new Type.Function(parameterTypes, returnType);
                objectScope.define(method.name(), methodType);
                this.scope = new Scope(objectScope);
                this.scope.define("$RETURN", returnType);
                this.scope.define("this", objectType);
                var parameters = new ArrayList<Ir.Stmt.Def.Parameter>();

                for (int i = 0; i < method.parameters().size(); i++) {
                    String paramName = method.parameters().get(i);
                    Type paramType = parameterTypes.get(i);
                    if (paramName.equals("this")) {
                        throw new AnalyzeException(
                                "Parameter cannot be named 'this'.",
                                Optional.of(method)
                        );
                    }
                    if (this.scope.resolve(paramName, true).isPresent()) {
                        throw new AnalyzeException(
                                "Duplicate parameter '" + paramName + "'.",
                                Optional.of(method)
                        );
                    }
                    this.scope.define(paramName, paramType);
                    parameters.add(new Ir.Stmt.Def.Parameter(paramName, paramType));
                }
                var body = new ArrayList<Ir.Stmt>();
                for (var stmt : method.body()) {
                    body.add(visit(stmt));
                }
                methods.add(new Ir.Stmt.Def(method.name(), parameters, returnType, body));
                this.scope = objectScope;
            }
            return new Ir.Expr.ObjectExpr(ast.name(), fields, methods, objectType);
        } finally {
            this.scope = original;
        }
    }

}
