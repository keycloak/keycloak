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

import java.util.HashSet;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import org.checkerframework.framework.source.SourceChecker;
import org.checkerframework.framework.source.SourceVisitor;
import org.checkerframework.framework.util.TreePathCacher;

/**
 * Reports uses of Infinispan remove return values that are unreliable during topology changes.
 * Cleanup calls that ignore the return value are permitted.
 * This checker catches common local patterns rather than performing general dataflow analysis.
 * For async removals, it checks immediate stage operations and futures initialized in a declaration.
 * It does not follow later assignments, aliases, escaped futures, or result-preserving stage chains.
 * Review ownership decisions involving async removal results even when this checker reports no error.
 *
 * @see <a href="https://github.com/infinispan/infinispan/issues/16703">Infinispan issue 16703</a>
 */
public final class InfinispanRemoveResultChecker extends SourceChecker {

    @Override
    public void initChecker() {
        // SourceChecker is normally used through BaseTypeChecker, which initializes this cache.
        treePathCacher = new TreePathCacher();
        super.initChecker();
    }

    @Override
    protected SourceVisitor<?, ?> createSourceVisitor() {
        return new SourceVisitor<Void, Void>(this) {
            private final Set<Element> asyncRemoveResults = new HashSet<>();

            @Override
            public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                if (tree.getMethodSelect() instanceof MemberSelectTree select) {
                    String method = select.getIdentifier().toString();
                    if (asyncRemoveResults.contains(trees.getElement(new TreePath(getCurrentPath(), select.getExpression())))
                            && asyncStageUseConsumesResult(method, tree, getCurrentPath())) {
                        InfinispanRemoveResultChecker.this.reportError(tree, "infinispan.remove.result");
                    }
                    int argumentCount = tree.getArguments().size();
                    boolean async = method.equals("removeAsync") || method.equals("removeWithVersionAsync");
                    String typeName = (method.equals("remove") || method.equals("removeAsync")) && (argumentCount == 1 || argumentCount == 2)
                            ? "org.infinispan.commons.api.BasicCache"
                            : (method.equals("removeWithVersion") || method.equals("removeWithVersionAsync")) && argumentCount == 2
                                    ? "org.infinispan.client.hotrod.RemoteCache"
                                    : null;
                    if (typeName == null) {
                        return super.visitMethodInvocation(tree, unused);
                    }
                    TypeElement cacheType = elements.getTypeElement(typeName);
                    TypeMirror receiver = trees.getTypeMirror(
                            new TreePath(getCurrentPath(), select.getExpression()));
                    if (cacheType != null && receiver != null
                            && types.isSubtype(types.erasure(receiver), types.erasure(cacheType.asType()))) {
                        if (async && getCurrentPath().getParentPath().getLeaf() instanceof VariableTree) {
                            asyncRemoveResults.add(trees.getElement(getCurrentPath().getParentPath()));
                        }
                        if (async ? asyncResultConsumed(getCurrentPath()) : resultUsed(getCurrentPath().getParentPath())) {
                            InfinispanRemoveResultChecker.this.reportError(tree, "infinispan.remove.result");
                        }
                    }
                }
                return super.visitMethodInvocation(tree, unused);
            }

            @Override
            public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                String method = tree.getName().toString();
                String typeName = method.equals("remove") || method.equals("removeAsync")
                        ? "org.infinispan.commons.api.BasicCache"
                        : method.equals("removeWithVersion") || method.equals("removeWithVersionAsync")
                                ? "org.infinispan.client.hotrod.RemoteCache"
                                : null;
                if (typeName != null) {
                    TypeElement cacheType = elements.getTypeElement(typeName);
                    TypeMirror receiver = trees.getTypeMirror(new TreePath(getCurrentPath(), tree.getQualifierExpression()));
                    if (cacheType != null && receiver != null
                            && types.isSubtype(types.erasure(receiver), types.erasure(cacheType.asType()))
                            && !voidTargetedFunctionalExpression(getCurrentPath())) {
                        InfinispanRemoveResultChecker.this.reportError(tree, "infinispan.remove.result");
                    }
                }
                return super.visitMemberReference(tree, unused);
            }

            private boolean resultUsed(TreePath parent) {
                while (parent != null && parent.getLeaf() instanceof ParenthesizedTree) {
                    parent = parent.getParentPath();
                }
                return parent != null && !(parent.getLeaf() instanceof ExpressionStatementTree)
                        && !voidTargetedFunctionalExpression(parent);
            }

            private boolean asyncResultConsumed(TreePath call) {
                TreePath parent = call.getParentPath();
                if (!(parent.getLeaf() instanceof MemberSelectTree select)) {
                    return false;
                }
                TreePath invocationPath = parent.getParentPath();
                if (!(invocationPath.getLeaf() instanceof MethodInvocationTree invocation)) {
                    return false;
                }
                return asyncStageUseConsumesResult(select.getIdentifier().toString(), invocation, invocationPath);
            }

            private boolean asyncStageUseConsumesResult(String method, MethodInvocationTree invocation, TreePath invocationPath) {
                if (method.equals("get") || method.equals("join") || method.equals("getNow") || method.equals("resultNow")) {
                    return resultUsed(invocationPath.getParentPath());
                }
                if ((method.equals("whenComplete") || method.equals("whenCompleteAsync"))
                        && !invocation.getArguments().isEmpty()
                        && invocation.getArguments().get(0) instanceof LambdaExpressionTree lambda) {
                    return firstLambdaParameterUsed(lambda);
                }
                if (method.equals("thenRun") || method.equals("thenRunAsync")) {
                    return false;
                }
                // Other callbacks can consume the result; reject them unless their behavior is known.
                return method.startsWith("then") || method.startsWith("handle") || method.startsWith("whenComplete");
            }

            private boolean firstLambdaParameterUsed(LambdaExpressionTree lambda) {
                if (lambda.getParameters().isEmpty()) {
                    return true;
                }
                VariableTree first = lambda.getParameters().get(0);
                String name = first.getName().toString();
                Boolean used = new TreeScanner<Boolean, Void>() {
                    @Override
                    public Boolean visitIdentifier(IdentifierTree tree, Void unused) {
                        return tree.getName().contentEquals(name);
                    }

                    @Override
                    public Boolean reduce(Boolean left, Boolean right) {
                        return Boolean.TRUE.equals(left) || Boolean.TRUE.equals(right);
                    }
                }.scan(lambda.getBody(), null);
                return Boolean.TRUE.equals(used);
            }

            private boolean voidTargetedFunctionalExpression(TreePath parent) {
                if (!(parent.getLeaf() instanceof LambdaExpressionTree)
                        && !(parent.getLeaf() instanceof MemberReferenceTree)) {
                    return false;
                }
                TypeMirror targetType = trees.getTypeMirror(parent);
                if (!(targetType instanceof DeclaredType declaredType)) {
                    return false;
                }
                TypeElement targetElement = (TypeElement) declaredType.asElement();
                int abstractMethods = 0;
                boolean returnsVoid = false;
                for (Element member : elements.getAllMembers(targetElement)) {
                    if (member.getKind() == ElementKind.METHOD && member.getModifiers().contains(Modifier.ABSTRACT)) {
                        abstractMethods++;
                        ExecutableType methodType = (ExecutableType) types.asMemberOf(declaredType, member);
                        returnsVoid = methodType.getReturnType().getKind() == TypeKind.VOID;
                    }
                }
                return abstractMethods == 1 && returnsVoid;
            }
        };
    }
}
