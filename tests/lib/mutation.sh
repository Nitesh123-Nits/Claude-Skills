# Sourced by check_tests_catch_bugs.sh in each domain.
# Expects: pom, template (folder), property (Maven property for that folder), test_class.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

expect_failure() { # description, file inside the template, sed expression, test that must fail
    rm -rf "$work/template"
    cp -R "$template" "$work/template"
    sed -i "$3" "$work/template/$2"
    if cmp -s "$work/template/$2" "$template/$2"; then
        echo "FAIL: '$1' changed nothing; update its pattern"; exit 1
    fi
    if mvn -B -ntp -q -f "$pom" clean test "-D$property=$work/template" "-Dtest=$test_class#$4" \
            > "$work/log" 2>&1; then
        echo "FAIL: $4 still passes with: $1"; exit 1
    fi
    if ! grep -q "$test_class.$4" "$work/log"; then
        echo "FAIL: the build broke for another reason with: $1"; cat "$work/log"; exit 1
    fi
    echo "ok: $4 catches: $1"
}
