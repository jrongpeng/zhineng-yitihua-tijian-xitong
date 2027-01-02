import java.util.regex.*;
Pattern SPLIT = Pattern.compile("[\\t|｜]+|\\u3000+| {2,}");
Pattern UNIT = Pattern.compile("^(10\\^\\d+/L|10[\\^E]?\\d*[/·]?L?|[a-zA-Z%/μ]{1,6}(/[a-zA-Z0-9\\^]{1,6})?|mmHg|mm/h|kg/m2|U/mL|mIU/L)$");
Pattern REF = Pattern.compile("^[<>≥≤]?\\s*\\d+(\\.\\d+)?\\s*([-~—–]{1,2}|至)\\s*[<>≥≤]?\\s*\\d+(\\.\\d+)?$|^[<>≥≤]\\s*\\d+(\\.\\d+)?$");
String line = "白细胞计数 WBC   11.2      10^9/L      3.5-9.5     H";
String[] ts = SPLIT.split(line.trim());
System.out.println("tokens=" + java.util.Arrays.toString(ts));
for (String t : ts) System.out.println("[" + t + "] unit=" + UNIT.matcher(t).matches() + " ref=" + REF.matcher(t).matches());
/exit
