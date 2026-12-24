<html>
<head>
    <meta name="layout" content="main"/>
    <title>Products</title>
</head>
<body>
<h1>All products</h1>
<ul>
    <g:render template="row" collection="${products}" var="product"/>
</ul>
</body>
</html>
