import { randomUUID } from 'node:crypto';
export const solutions = {
    Python: 'a,b=map(int,input().split());print(a+b)',

    JavaScript: `
const fs = require('fs');
const [a,b] = fs.readFileSync(0,'utf8')
    .trim().split(/\\s+/).map(Number);
console.log(a+b);
`,

    Java: `
import java.util.Scanner;
public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        System.out.println(sc.nextInt()+sc.nextInt());
    }
}
`,

    C: `
#include <stdio.h>
int main(void) {
    int a,b;
    scanf("%d %d",&a,&b);
    printf("%d\\n",a+b);
    return 0;
}
`,

    'C++': `
#include <iostream>
int main() {
    int a,b;
    std::cin >> a >> b;
    std::cout << a+b << std::endl;
    return 0;
}
`
};

export function createProblem() {
    return {
        title: `QA Personal Problem ${randomUUID()}`,
        level: 'EASY',
        category: '구현',
        time: 5,
        description: '두 정수를 입력받아 합을 출력하세요.',
        input: '3 5',
        output: '8',
        hint: '두 정수를 더하세요.',
        referenceSolution: solutions.Python,
        referenceSolutions: { ...solutions },
        testCases: [
            { input: '3 5', expectedOutput: '8' },
            { input: '10 20', expectedOutput: '30' },
            { input: '-4 7', expectedOutput: '3' },
            { input: '0 0', expectedOutput: '0' },
            { input: '-5 -3', expectedOutput: '-8' }
        ]
    };
}
