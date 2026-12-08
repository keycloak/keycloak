/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.checker;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.util.TreePath;
import org.checkerframework.framework.source.SourceChecker;
import org.checkerframework.framework.source.SourceVisitor;
import org.checkerframework.framework.util.TreePathCacher;

/** Checks formatted JBoss logging calls in selected classes. */
@SupportedOptions("logValuesClasses")
public final class LogValuesChecker extends SourceChecker {

    private static final String LOG_VALUES = "org.keycloak.common.util.LogValues";

    @Override
    public void initChecker() {
        treePathCacher = new TreePathCacher();
        super.initChecker();
    }

    @Override
    protected SourceVisitor<?, ?> createSourceVisitor() {
        return new SourceVisitor<Void, Void>(this) {
            private final Set<String> selectedClasses = configuredClasses();
            private boolean checkLogValues;

            private Set<String> configuredClasses() {
                String option = processingEnv.getOptions().get("logValuesClasses");
                return option == null || option.isBlank() ? null : Arrays.stream(option.split(","))
                        .map(String::trim).collect(Collectors.toSet());
            }

            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                boolean previous = checkLogValues;
                Element element = trees.getElement(getCurrentPath());
                checkLogValues = previous || element instanceof TypeElement type
                        && (selectedClasses == null || selectedClasses.contains(type.getQualifiedName().toString()));
                try {
                    return super.visitClass(tree, unused);
                } finally {
                    checkLogValues = previous;
                }
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                if (!checkLogValues || !(tree.getMethodSelect() instanceof MemberSelectTree select)
                        || !isFormattedLogMethod(select.getIdentifier().toString())) {
                    return super.visitMethodInvocation(tree, unused);
                }

                TypeElement loggerType = elements.getTypeElement("org.jboss.logging.Logger");
                TypeMirror receiver = trees.getTypeMirror(new TreePath(getCurrentPath(), select.getExpression()));
                if (loggerType == null || receiver == null
                        || !types.isSubtype(types.erasure(receiver), types.erasure(loggerType.asType()))) {
                    return super.visitMethodInvocation(tree, unused);
                }

                // The first argument is the format, or a Throwable followed by the format.
                int firstValue = tree.getArguments().isEmpty() ? 0 : isString(tree.getArguments().get(0)) ? 1 : 2;
                for (int i = firstValue; i < tree.getArguments().size(); i++) {
                    ExpressionTree value = tree.getArguments().get(i);
                    if (isCharSequence(value) && !isLiteral(value) && !isLogValuesQuote(value)) {
                        LogValuesChecker.this.reportError(value, "log.value.unquoted");
                    }
                }
                return super.visitMethodInvocation(tree, unused);
            }

            private boolean isFormattedLogMethod(String method) {
                return method.equals("tracef") || method.equals("debugf") || method.equals("infof")
                        || method.equals("warnf") || method.equals("errorf") || method.equals("fatalf");
            }

            private boolean isString(ExpressionTree expression) {
                TypeElement stringType = elements.getTypeElement("java.lang.String");
                TypeMirror type = trees.getTypeMirror(new TreePath(getCurrentPath(), expression));
                return stringType != null && type != null && types.isSameType(type, stringType.asType());
            }

            private boolean isCharSequence(ExpressionTree expression) {
                TypeElement charSequenceType = elements.getTypeElement("java.lang.CharSequence");
                TypeMirror type = trees.getTypeMirror(new TreePath(getCurrentPath(), expression));
                return charSequenceType != null && type != null
                        && types.isSubtype(types.erasure(type), types.erasure(charSequenceType.asType()));
            }

            private ExpressionTree unparenthesized(ExpressionTree expression) {
                while (expression instanceof ParenthesizedTree parenthesized) {
                    expression = parenthesized.getExpression();
                }
                return expression;
            }

            private boolean isLiteral(ExpressionTree expression) {
                return unparenthesized(expression) instanceof LiteralTree;
            }

            private boolean isLogValuesQuote(ExpressionTree expression) {
                expression = unparenthesized(expression);
                if (!(expression instanceof MethodInvocationTree invocation)) {
                    return false;
                }
                Element method = trees.getElement(new TreePath(getCurrentPath(), invocation));
                return method instanceof ExecutableElement executable
                        && executable.getSimpleName().contentEquals("quote")
                        && executable.getEnclosingElement() instanceof TypeElement owner
                        && owner.getQualifiedName().contentEquals(LOG_VALUES);
            }
        };
    }
}
