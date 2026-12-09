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

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.util.TreePath;
import org.checkerframework.framework.source.SourceChecker;
import org.checkerframework.framework.source.SourceVisitor;
import org.checkerframework.framework.util.TreePathCacher;

/**
 * Reports uses of Infinispan remove return values that are unreliable during topology changes.
 * Cleanup calls that ignore the return value are permitted.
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
            @Override
            public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                if (tree.getMethodSelect() instanceof MemberSelectTree select) {
                    String method = select.getIdentifier().toString();
                    int argumentCount = tree.getArguments().size();
                    String typeName = method.equals("remove") && (argumentCount == 1 || argumentCount == 2)
                            ? "org.infinispan.commons.api.BasicCache"
                            : method.equals("removeWithVersion") && argumentCount == 2
                                    ? "org.infinispan.client.hotrod.RemoteCache"
                                    : null;
                    if (typeName == null) {
                        return super.visitMethodInvocation(tree, unused);
                    }
                    TypeElement cacheType = elements.getTypeElement(typeName);
                    TypeMirror receiver = trees.getTypeMirror(
                            new TreePath(getCurrentPath(), select.getExpression()));
                    if (cacheType != null && receiver != null
                            && types.isSubtype(types.erasure(receiver), types.erasure(cacheType.asType()))
                            && resultUsed(getCurrentPath().getParentPath())) {
                        InfinispanRemoveResultChecker.this.reportError(tree, "infinispan.remove.result");
                    }
                }
                return super.visitMethodInvocation(tree, unused);
            }

            private boolean resultUsed(TreePath parent) {
                while (parent != null && parent.getLeaf() instanceof ParenthesizedTree) {
                    parent = parent.getParentPath();
                }
                return parent != null && !(parent.getLeaf() instanceof ExpressionStatementTree)
                        && !voidTargetedLambda(parent);
            }

            private boolean voidTargetedLambda(TreePath parent) {
                if (!(parent.getLeaf() instanceof LambdaExpressionTree)) {
                    return false;
                }
                TypeMirror targetType = trees.getTypeMirror(parent);
                if (!(targetType instanceof DeclaredType declaredType)) {
                    return false;
                }
                TypeElement targetElement = (TypeElement) declaredType.asElement();
                for (Element member : elements.getAllMembers(targetElement)) {
                    if (member.getKind() == ElementKind.METHOD && member.getModifiers().contains(Modifier.ABSTRACT)) {
                        ExecutableType methodType = (ExecutableType) types.asMemberOf(declaredType, member);
                        if (methodType.getReturnType().getKind() == TypeKind.VOID) {
                            return true;
                        }
                    }
                }
                return false;
            }
        };
    }
}
