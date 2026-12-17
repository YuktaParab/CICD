import java.util.Scanner;

// Intentionally broken fixture for self-healing regression tests. Do not fix this file.
public class Bank {

    String bankName = "Fixture Savings Bank";
    static double interestRate = 0.04;

    public static void main(String[] args) {
        System.out.println("Welcome to " + bankName);
        int accountNumber = "ACC10492";
        int[] deposits = new int[3]{ 100, 250, 75 };
        System.out.println("Account " + accountNumber + " opened")
        System.out.println("Interest: " + interest(1000.0));
    }

    static double interest(double principal) {
        double total = principal * interestRate;
    }
}
