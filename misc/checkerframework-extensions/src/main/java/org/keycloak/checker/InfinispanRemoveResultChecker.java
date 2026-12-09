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

import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;

import com.sun.source.tree.ExpressionStatementTree;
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
                return parent != null && !(parent.getLeaf() instanceof ExpressionStatementTree);
            }
        };
    }
}
