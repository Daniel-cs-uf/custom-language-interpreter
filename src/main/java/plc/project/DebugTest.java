package plc.project;

import plc.project.lexer.*;
import plc.project.parser.*;
import java.util.*;

public class DebugTest {
    public static void main(String[] args) {
        try {
            String input = "IF n <= 0 DO RETURN 1; END";
            System.out.println("Input: " + input);
            System.out.println();
            
            // Test lexer
            Lexer lexer = new Lexer(input);
            List<Token> tokens = lexer.lex();
            System.out.println("=== LEXER OUTPUT ===");
            for (int i = 0; i < tokens.size(); i++) {
                Token t = tokens.get(i);
                System.out.println(i + ": [" + t.type() + "] '" + t.literal() + "'");
            }
            System.out.println();
            
            // Test parser
            System.out.println("=== PARSER OUTPUT ===");
            Parser parser = new Parser(tokens);
            Ast ast = parser.parse("stmt");
            System.out.println("Success! Parsed: " + ast);
            
        } catch (Exception e) {
            System.out.println("ERROR: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
